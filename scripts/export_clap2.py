#!/usr/bin/env python3
"""Export Soundprint's CLAP2 audio tower and precompute mood embeddings.

Install the model-export dependencies first (PyTorch, Transformers, ONNX and
ONNX Runtime). The model is kept local to this command; only the ONNX audio
encoder and the small mood embedding JSON are written into the repository.
"""

from __future__ import annotations

import hashlib
import json
from pathlib import Path
from types import MethodType

import onnxruntime as ort
import torch
import torch.nn.functional as F
from onnxruntime.quantization import QuantType, quantize_dynamic
from transformers import AutoModel, AutoTokenizer
import open_clip
from open_clip.audio.naflex_audio import AudioNaFlexCfg
from open_clip.audio.dsp import mel_filterbank


ROOT = Path(__file__).resolve().parents[1]
MODEL_ID = "laion/clap2-small-audioxl-s1B"
MODEL_DIR = ROOT / "clapmodels"
FP32_PATH = MODEL_DIR / "clap2_audio_fp32.onnx"
INT8_PATH = MODEL_DIR / "clap2_audio_int8.onnx"
MOOD_PATH = ROOT / "app/src/main/assets/mood_embeddings.json"

MOODS = {
    "Workout": "High energy fast tempo electronic, hip-hop, or rock workout music with heavy driving drums, punchy bass, and motivating rhythm.",
    "Chill": "Relaxed slow to mid-tempo lo-fi chill music with warm electric piano, smooth bassline, and mellow laid-back atmosphere.",
    "Sleep": "Very quiet, slow, peaceful ambient instrumental music for sleeping with soft warm pads, gentle piano, and no drums.",
    "Instrumental": "Purely instrumental music track with guitars, piano, synths, or strings and completely no singing, vocals, or spoken words.",
    "Intense": "Dark, aggressive, intense dramatic music with heavy distortion, loud powerful percussion, and high tension.",
    "Confident": "Upbeat, bold, confident groove with punchy drums, swagger, rhythmic bounce, and bright energetic vibe.",
    "Focus": "Steady, minimal, unobtrusive instrumental background music for deep concentration and studying without distracting vocals.",
    "Sad": "Slow, melancholic, emotional ballad with expressive vocals, soft piano or acoustic guitar, and sorrowful mood.",
}


class AudioOnly(torch.nn.Module):
    def __init__(self, model: torch.nn.Module, audio_cfg: AudioNaFlexCfg):
        super().__init__()
        self.model = model
        self.audio_cfg = audio_cfg

    def forward(self, audio: torch.Tensor) -> torch.Tensor:
        if self.audio_cfg is None:
            embeddings = self.model.get_audio_features(audio)
            return F.normalize(embeddings, p=2, dim=-1)
        # CLAP2's public OpenCLIP implementation accepts NaFlex audio patches,
        # not raw waveforms. Keep its released frontend inside the ONNX graph so
        # Android can supply the requested [batch, samples] waveform directly.
        spectrum = torch.stft(
            audio,
            n_fft=self.audio_cfg.window_size,
            hop_length=self.audio_cfg.hop_size,
            win_length=self.audio_cfg.window_size,
            window=torch.hann_window(self.audio_cfg.window_size, device=audio.device, dtype=audio.dtype),
            center=True,
            pad_mode="reflect",
            return_complex=False,
        )
        power = spectrum.square().sum(dim=-1)
        filters = mel_filterbank(
            self.audio_cfg.window_size // 2 + 1,
            float(self.audio_cfg.fmin),
            float(self.audio_cfg.fmax),
            self.audio_cfg.n_mels,
            self.audio_cfg.sample_rate,
        ).to(device=audio.device, dtype=audio.dtype)
        mel = (10.0 * torch.log10(torch.clamp(torch.matmul(power.transpose(-1, -2), filters).transpose(-1, -2), min=1e-10))).transpose(-1, -2)
        patch_time = self.audio_cfg.patch_time
        frame_count = mel.shape[-2]
        pad_frames = (patch_time - frame_count % patch_time) % patch_time
        floor = mel.amin(dim=(-2, -1), keepdim=True).expand(-1, pad_frames, self.audio_cfg.n_mels)
        mel = torch.cat((mel, floor), dim=-2)
        freq_patches = self.audio_cfg.n_mels // self.audio_cfg.patch_freq
        time_patches = mel.shape[-2] // patch_time
        patches = mel.reshape(
            mel.shape[0], time_patches, patch_time, freq_patches, self.audio_cfg.patch_freq
        ).permute(0, 3, 1, 4, 2).reshape(
            mel.shape[0], freq_patches * time_patches,
            self.audio_cfg.patch_freq * patch_time,
        )
        token_count = patches.shape[1]
        freq_coords = torch.arange(freq_patches, device=audio.device, dtype=torch.long).repeat_interleave(time_patches)
        time_coords = torch.arange(time_patches, device=audio.device, dtype=torch.long).repeat(freq_patches)
        patch_coord = torch.stack((freq_coords, time_coords), dim=-1)
        patch_coord = patch_coord.unsqueeze(0).expand(audio.shape[0], -1, -1)
        patch_valid = torch.ones((audio.shape[0], token_count), device=audio.device, dtype=torch.bool)
        audio_patches = {"patches": patches, "patch_coord": patch_coord, "patch_valid": patch_valid}
        embeddings = self.model.encode_audio(audio_patches, normalize=True)
        if hasattr(embeddings, "pooler_output"):
            embeddings = embeddings.pooler_output
        elif hasattr(embeddings, "audio_embeds"):
            embeddings = embeddings.audio_embeds
        elif isinstance(embeddings, (tuple, list)):
            embeddings = embeddings[0]
        return F.normalize(embeddings, p=2, dim=-1)


def normalize_vectors(vectors: torch.Tensor) -> list[list[float]]:
    vectors = F.normalize(vectors.float(), p=2, dim=-1).cpu()
    return [[float(value) for value in row] for row in vectors.tolist()]


def make_export_friendly(model: torch.nn.Module) -> None:
    """Replace fused RMSNorm kernels with the mathematically equivalent opset-17 form."""
    def rms_norm(module: torch.nn.Module, values: torch.Tensor) -> torch.Tensor:
        normalized_dims = tuple(range(values.ndim - len(module.normalized_shape), values.ndim))
        normalized = values * torch.rsqrt(values.square().mean(dim=normalized_dims, keepdim=True) + module.eps)
        return normalized * module.weight if getattr(module, "weight", None) is not None else normalized

    for module in model.modules():
        if "rmsnorm" in module.__class__.__name__.lower() and hasattr(module, "normalized_shape"):
            module.forward = MethodType(rms_norm, module)


def main() -> None:
    MODEL_DIR.mkdir(parents=True, exist_ok=True)
    MOOD_PATH.parent.mkdir(parents=True, exist_ok=True)
    print(f"Loading {MODEL_ID} on CPU", flush=True)
    try:
        model = AutoModel.from_pretrained(MODEL_ID, trust_remote_code=True).cpu().eval()
        if not callable(getattr(model, "get_audio_features", None)):
            raise RuntimeError("The loaded Transformers model has no get_audio_features method")
        tokenizer = AutoTokenizer.from_pretrained(MODEL_ID, trust_remote_code=True)
        text_encoder = lambda prompts: model.get_text_features(**tokenizer(prompts, padding=True, truncation=True, return_tensors="pt"))
        audio_only = AudioOnly(model, None).eval()
    except (ValueError, KeyError, OSError, RuntimeError) as error:
        # The current Hugging Face checkpoint advertises model_type=clap2 but
        # does not include auto_map code. Its model card documents OpenCLIP as
        # the supported loader. Use the exact released weights and API instead.
        print(f"Transformers loader unavailable ({error}); using official OpenCLIP implementation", flush=True)
        model, _preprocess_train, _preprocess_eval = open_clip.create_model_and_transforms(f"hf-hub:{MODEL_ID}")
        model = model.cpu().eval()
        tokenizer = open_clip.get_tokenizer(f"hf-hub:{MODEL_ID}")
        audio_cfg = AudioNaFlexCfg.from_clip_audio_cfg(model.audio.cfg)
        audio_only = AudioOnly(model, audio_cfg).eval()
        text_encoder = lambda prompts: model.encode_text(tokenizer(prompts), normalize=True)

    make_export_friendly(model)

    # 32 kHz mono waveform: CLAP2's released NaFlex tower traces its internal
    # token grid from the waveform length. Keep the model window fixed at 20 s;
    # the Kotlin decoder supplies the centered/full clip and pads shorter clips.
    example = torch.zeros((1, 640_000), dtype=torch.float32)
    print(f"Exporting audio tower to {FP32_PATH}", flush=True)
    torch.onnx.export(
        audio_only,
        (example,),
        str(FP32_PATH),
        input_names=["audio"],
        output_names=["audio_embedding"],
        dynamic_axes={
            "audio": {0: "batch"},
            "audio_embedding": {0: "batch"},
        },
        opset_version=17,
        do_constant_folding=True,
        dynamo=False,
    )

    print("Encoding mood prompts", flush=True)
    with torch.inference_mode():
        text_features = text_encoder(list(MOODS.values()))
        if hasattr(text_features, "pooler_output"):
            text_features = text_features.pooler_output
        elif hasattr(text_features, "text_embeds"):
            text_features = text_features.text_embeds
        elif isinstance(text_features, (tuple, list)):
            text_features = text_features[0]
        embeddings = normalize_vectors(text_features)

    mood_payload = {
        "model": MODEL_ID,
        "embedding_dimension": len(embeddings[0]),
        "moods": {
            label: {"prompt": prompt, "embedding": vector}
            for (label, prompt), vector in zip(MOODS.items(), embeddings, strict=True)
        },
    }
    MOOD_PATH.write_text(json.dumps(mood_payload, indent=2) + "\n", encoding="utf-8")

    print(f"Quantizing to {INT8_PATH}", flush=True)
    quantize_dynamic(str(FP32_PATH), str(INT8_PATH), weight_type=QuantType.QInt8)
    FP32_PATH.unlink()

    # Fail early if the exported and quantized model cannot be opened by the
    # same ONNX Runtime family used by the Android app.
    session = ort.InferenceSession(str(INT8_PATH), providers=["CPUExecutionProvider"])
    input_meta = session.get_inputs()[0]
    if input_meta.name != "audio" or len(input_meta.shape) != 2:
        raise RuntimeError(f"Unexpected ONNX audio input: {input_meta.name} {input_meta.shape}")

    digest = hashlib.sha256(INT8_PATH.read_bytes()).hexdigest()
    print(f"CLAP2 ONNX SHA-256: {digest}", flush=True)
    print(f"ONNX size: {INT8_PATH.stat().st_size:,} bytes", flush=True)
    print(f"Mood embeddings: {MOOD_PATH}", flush=True)


if __name__ == "__main__":
    main()
