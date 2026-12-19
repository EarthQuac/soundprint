#!/usr/bin/env python3
"""Export CLAP2-S audio ONNX and the 17 curated Soundprint mood and moment embeddings."""
from __future__ import annotations
import hashlib,json,sys
from pathlib import Path
from types import MethodType
import onnxruntime as ort
import onnx
import open_clip,torch
import torch.nn.functional as F
from onnxruntime.quantization import QuantType,quantize_dynamic
from open_clip.audio.dsp import mel_filterbank
from open_clip.audio.naflex_audio import AudioNaFlexCfg
ROOT=Path(__file__).resolve().parents[1]
MODEL_ID="laion/clap2-small-audioxl-s1B"; MODEL_DIR=ROOT/"clapmodels"
FP32_PATH=MODEL_DIR/"clap2_audio_fp32.onnx"; INT8_PATH=MODEL_DIR/"clap2_audio_int8.onnx"
SHA_PATH=MODEL_DIR/"model.sha256"; MOOD_PATH=ROOT/"app/src/main/assets/mood_embeddings.json"
SAMPLE_RATE=32000; MAX_SECONDS=30; PATCH_SIZE=16; PATCH_HOP=320; MAX_FREQ_PATCHES=8; MAX_TIME_PATCHES=188
# Hype captures attitude-driven rap intensity, distinct from dance energy and exercise cadence.
MOODS=[
 ("work_out","Working out","Moment","Functional training music for lifting, strength sessions and demanding exercise sets: hard rock, metal, gym-focused hip-hop and trap with a strong repeatable pulse, weighty kick-and-snare impacts, thick bass, clear rhythmic accents and a steady groove that can carry repeated sets. The sound should feel physical, muscular and forceful, with consistent beat impact and momentum. Prioritize a dependable training drive over lyrical storytelling, cinematic tension, rebellious swagger or dramatic anthem-style builds. Avoid bright dance-pop, celebratory party grooves and the lighter continuous four-on-the-floor pulse of cardio music."),
 ("feel_good","Feel good","Main Mood","Warm, optimistic songs that feel immediately happy and easy to sing along with: bright major-key pop, soul, funk, disco, sunny Afrobeats and melodic indie with clear tuneful vocals, memorable choruses, buoyant bass, handclaps or light live drums and rich warm chords. Prioritize friendly melody, emotional lift and positive warmth. Avoid aggressive distorted training music, dark minor-key tension, beatless ambience and hard festival drops."),
 ("energize","Energize","Main Mood","High-motion electronic dance music that creates an immediate surge of energy: house, techno, EDM and dance-pop with a steady four-on-the-floor kick, crisp electronic claps, fast hi-hats, pulsing synth bass, bright arpeggiators, rising risers, sidechain movement and dramatic drops. The defining sound is continuous dance-floor propulsion and electronic excitement, not heavy half-time rap or metal for strength training, and not a light melodic singalong."),
 ("romantic","Romantic","Main Mood","Romantic songs with an affectionate, intimate love-song mood: tender expressive vocals, warm major or gently bittersweet chords, memorable melodic phrasing, soft piano or acoustic guitar, smooth R&B and soul textures, rounded bass, restrained drums and subtle strings or warm sustained pads. Use a relaxed slow-to-midtempo pulse and close, warm production that feels devoted, caring and emotionally close. Include romantic pop, soul, R&B, acoustic ballads, soft rock, mellow Latin and other song-based styles; focus on musical tenderness and chemistry rather than the word 'love' alone. Keep this distinct from sorrowful breakup ballads, general peaceful music without an affectionate theme, sleepy ambient sound and energetic party or dance music."),
 ("focus","Focus","Main Mood","Functional background music for concentration: mostly instrumental lo-fi beat tapes, minimal hip-hop loops, restrained electronic pulses and repetitive piano or guitar patterns with low dynamic range, simple harmony, soft muted percussion and very few melodic changes. The track should be steady and unobtrusive, with no prominent lead singer, no dramatic chorus, no big drop and no sudden transition. Prefer a quiet repeating work rhythm over emotional storytelling or spacious sleep ambience."),
 ("sleep","Sleep","Main Mood","Sleep-oriented sound with minimal stimulation: very slow lullaby, sparse solo piano, soft music-box notes, gentle sustained strings and smooth ambient pads with no drums, no bass groove, no prominent vocals, no sharp transients and almost no rhythmic pulse. Notes should be widely spaced and dynamics should remain quiet and even, creating a drifting bedtime atmosphere. Avoid the awake vocal groove of Wind down, the repetitive beat of Focus and all energetic percussion."),
 ("peaceful","Peaceful","Main Mood","Serene, emotionally settled music for feeling calm and at ease while fully awake: gentle acoustic guitar or piano, soft ambient textures, delicate strings, warm sustained chords and unhurried natural melodies. Keep the dynamics smooth and the rhythm light or absent, with a sense of openness, safety and quiet contentment. This is not sorrowful or heartbreak-focused, not beat-driven concentration music and not near-silent bedtime lullaby music."),
 ("sad_melancholy","Sad","Main Mood","Emotionally sad, wistful and melancholic songs for sitting with difficult feelings: minor-key piano ballads, plaintive acoustic guitar, expressive strings, slow or restrained drums, intimate vulnerable vocals and lyrics about loss, loneliness, longing or heartbreak. Favor bittersweet harmony, aching melodic phrases and a reflective emotional weight. Unlike peaceful music, the feeling should be clearly sorrowful; avoid upbeat party grooves, triumphant energy and neutral background ambience."),
 ("party","Party","Main Mood","Social celebration music made for a lively party with people dancing and singing together: infectious dance-pop, disco, Afrobeats, Latin dance, house and upbeat pop with strong danceable grooves, punchy drums, buoyant bass, bright hooks, call-and-response vocals, memorable choruses and energetic transitions. The sound should feel communal, festive and joyful, with a crowd-ready singalong quality. Distinguish it from solitary workout intensity and from instrumental electronic focus or running-cadence music."),
 ("hype","Hype","Main Mood","High-adrenaline, defiant rap and rap-rock with commanding urgent vocals, gritty bass, hard punchy drums, distorted guitars, dark cinematic piano or synths, tense builds and explosive hooks. The mood is swaggering, fearless, determined and emotionally charged, like gearing up for a showdown. Prefer dramatic lyrical intensity over dance-pop bounce, repetitive gym beats or party singalongs; relaxed or playful rap is not Hype."),
 ("morning_run","Running in the morning","Moment","Motivating, rhythmically engaging music suited to an outdoor morning run, with a clear, steady pulse that helps maintain a comfortable running cadence and enough forward momentum to keep moving. Include a broad range of suitable styles such as pop, hip-hop and rap, Afrobeats, rock, electronic, dance, and other upbeat song-based music. Vocals may be present or absent; genre, instrumentation, tempo, and production can vary. Favor an encouraging, purposeful, energized feel and a consistent groove, but do not require a specific BPM, a four-on-the-floor beat, electronic instruments, or one fixed intensity. Distinguish this from strength-training music selected mainly for heavy, forceful impacts, and from relaxed road-trip anthems or calm walking music."),
 ("after_work","Unwinding after work","Moment","A warm evening decompression soundtrack after leaving work: mid-tempo neo-soul, smooth R&B, mellow funk and laid-back hip-hop with rounded electric bass, Rhodes or jazzy electric piano, relaxed pocket drums, subtle syncopation and intimate soulful vocals. It should feel like unwinding in a comfortable lounge or at home, with an easy groove and human warmth. Avoid sleepy beatless ambience, bright morning-running rhythms, peak-time club drops and the soft acoustic-folk character of general Wind down."),
 ("rainy_night_drive","Driving on a rainy night","Moment","Cinematic, subdued music for driving alone through rain after dark: slow downtempo synthwave, atmospheric electronic, ambient R&B and film-score textures with long reverb tails, sustained minor-key pads, distant shimmering arpeggios, deep smooth sub-bass and a sparse measured electronic pulse. The sound should feel enclosed, reflective and blurred by rain, with spacious sustained layers rather than a clear footstep beat. Avoid dry boom-bap walking drums, bright guitar choruses and high-energy dance drops."),
 ("night_walking","Walking at night","Moment","A rhythmic urban soundtrack for walking through city streets at night: mid-tempo trip-hop, boom-bap, dark alternative hip-hop and understated post-punk with dry close kick-and-snare patterns, a clear steady walking groove, crisp percussion, restrained bass riffs, muted guitar or short synth stabs and understated intimate vocals. Keep the beat grounded and street-level, with little wash or cinematic reverb. This is a paced walking rhythm, not the spacious sustained synth atmosphere of a rainy car ride."),
 ("road_trip","On the road","Moment","A wide-open long-drive soundtrack led by live-band guitars: classic rock, rootsy indie rock, country-rock and melodic pop-rock with strummed acoustic or ringing electric guitars, live kit drums, open snare, warm bass guitar, vocal harmonies and huge memorable singalong choruses. Favor a relaxed-to-driving 95–125 BPM road-anthem feel with changing sections and a sense of distance, freedom and shared adventure. Avoid electronic running-cadence loops, heavy gym half-time beats and nocturnal rain-soaked synth ambience."),
 ("studying","Studying","Moment","Steady, unobtrusive music for reading, learning and sustained concentration: instrumental lo-fi hip-hop, gentle jazz-hop, minimal electronic textures, soft piano or guitar loops and restrained percussion. Keep the arrangement predictable, the dynamics even and the harmony calm but awake, with very few sudden changes and no dominant vocals. It should support focus over a long study session without becoming sleepy ambient music or energetic workout music."),
 ("winding_down","Winding down","Moment","Gentle, end-of-day music for gradually slowing down and letting the day go: mellow acoustic soul, soft indie, warm downtempo R&B and relaxed singer-songwriter tracks with tender vocals, rounded bass, brushed drums, soft piano or guitar and smooth sustained chords. Keep a relaxed human song structure and a calm, comforting mood. Avoid strong dance grooves, intense training beats, dramatic heartbreak ballads and near-silent sleep ambience."),
]
class AudioOnly(torch.nn.Module):
 def __init__(self,model:torch.nn.Module,cfg:AudioNaFlexCfg,pad_to_max:bool=True):
  super().__init__(); self.model=model; self.cfg=cfg; self.pad_to_max=pad_to_max
  if cfg.n_mels!=128: raise RuntimeError(f"CLAP2-S expects 128 mel bins, got {cfg.n_mels}")
  if cfg.hop_size!=PATCH_HOP: raise RuntimeError(f"CLAP2-S expects 320-sample hop, got {cfg.hop_size}")
 def forward(self,audio:torch.Tensor)->torch.Tensor:
  c=self.cfg
  spec=torch.stft(audio,n_fft=c.window_size,hop_length=c.hop_size,win_length=c.window_size,
   window=torch.hann_window(c.window_size,device=audio.device,dtype=audio.dtype),
   center=True,pad_mode="reflect",return_complex=False)
  power=spec.square().sum(dim=-1)
  filters=mel_filterbank(c.window_size//2+1,float(c.fmin),float(c.fmax),c.n_mels,c.sample_rate).to(device=audio.device,dtype=audio.dtype)
  mel_power=torch.matmul(power.transpose(-1,-2),filters)
  mel=10.0*torch.log10(torch.clamp(mel_power,min=1e-10))
  # CLAP2-S uses 128 mel bins split into non-overlapping 16x16 patches.
  # The previous frequency patch width doubled the tokens (2016 vs 1008).
  pt=PATCH_SIZE; pf=PATCH_SIZE; nf=c.n_mels//pf
  if self.pad_to_max:
   # Preserve a fixed NaFlex token grid while deriving the valid-token mask
   # from the ONNX waveform's runtime shape (not the example trace length).
   # 30s at 32kHz/320-hop produces at most 3001 STFT frames; 3008 rounds
   # that up to 188 complete time patches.
   frame_count=torch._shape_as_tensor(mel)[-2]
   max_frames=MAX_TIME_PATCHES*pt
   floor=mel.amin(dim=(-2,-1),keepdim=True)
   padding=floor.expand(-1,max_frames,c.n_mels)[:, :max_frames-frame_count, :]
   mel=torch.cat((mel,padding),dim=1)
   nt=torch.div(frame_count+pt-1,pt,rounding_mode="floor")
   coord_time=MAX_TIME_PATCHES
  else:
   frames=mel.shape[-2]; pad=(pt-frames%pt)%pt
   floor=mel.amin(dim=(-2,-1),keepdim=True).expand(-1,pad,c.n_mels)
   mel=torch.cat((mel,floor),dim=-2)
   nt=mel.shape[-2]//pt
   coord_time=nt
  patches=mel.reshape(mel.shape[0],coord_time,pt,nf,pf).permute(0,3,1,4,2)
  patches=patches.reshape(mel.shape[0],nf*coord_time,pf*pt)
  fc=torch.arange(nf,device=audio.device,dtype=torch.long).repeat_interleave(coord_time)
  tc=torch.arange(coord_time,device=audio.device,dtype=torch.long).repeat(nf)
  # Explicitly concatenate [1,N,1] axes. torch.stack traced as a flattened
  # 2N Concat by the legacy exporter, creating the 3008-vs-1504 shape fault.
  coords=torch.cat((fc.reshape(1,-1,1),tc.reshape(1,-1,1)),dim=-1)
  coords=coords.expand(audio.shape[0],-1,-1)
  if self.pad_to_max:
   valid_time=(torch.arange(MAX_TIME_PATCHES,device=audio.device)<nt)
   valid=valid_time.reshape(1,1,MAX_TIME_PATCHES).expand(audio.shape[0],nf,MAX_TIME_PATCHES).reshape(audio.shape[0],-1)
  else:
   valid=torch.ones((audio.shape[0],patches.shape[1]),device=audio.device,dtype=torch.bool)
  out=self.model.encode_audio({"patches":patches,"patch_coord":coords,"patch_valid":valid},normalize=True)
  if hasattr(out,"pooler_output"): out=out.pooler_output
  elif hasattr(out,"audio_embeds"): out=out.audio_embeds
  elif isinstance(out,(tuple,list)): out=out[0]
  return F.normalize(out,p=2,dim=-1)
def normalize_rows(x):
 x=F.normalize(x.float(),p=2,dim=-1).cpu()
 return [[float(v) for v in row] for row in x.tolist()]

def encode_text_rows(model,tokenizer,prompts):
 with torch.inference_mode(): text_features=model.encode_text(tokenizer(prompts),normalize=True)
 if hasattr(text_features,"pooler_output"): text_features=text_features.pooler_output
 elif hasattr(text_features,"text_embeds"): text_features=text_features.text_embeds
 elif isinstance(text_features,(tuple,list)): text_features=text_features[0]
 return normalize_rows(text_features)

def export_mood_embeddings_only():
 print(f"Loading {MODEL_ID} text encoder through official OpenCLIP API",flush=True)
 model,_=open_clip.create_model_from_pretrained(f"hf-hub:{MODEL_ID}"); model=model.cpu().eval()
 tokenizer=open_clip.get_tokenizer(f"hf-hub:{MODEL_ID}")
 old=json.loads(MOOD_PATH.read_text(encoding="utf-8"))
 old_by_id={item["id"]:item for item in old}
 romantic=next(item for item in MOODS if item[0]=="romantic")
 romantic_vector=encode_text_rows(model,tokenizer,[romantic[3]])[0]
 legacy_ids={"romantic":"wind_down"}
 payload=[]
 for mood in MOODS:
  previous=old_by_id.get(mood[0]) or old_by_id.get(legacy_ids.get(mood[0],""))
  if mood[0]!="romantic" and previous is None:
   raise RuntimeError(f"Existing CLAP2 embedding is missing for {mood[0]}")
  vector=romantic_vector if mood[0]=="romantic" else previous["vector"]
  payload.append({"id":mood[0],"label":mood[1],"category":mood[2],"prompt":mood[3],"vector":vector})
 if len(payload)!=len(MOODS): raise RuntimeError("Mood embedding count does not match the curated catalog")
 MOOD_PATH.write_text(json.dumps(payload,indent=2)+"\n",encoding="utf-8")
 print(f"Regenerated the Romantic CLAP2 embedding; preserved {len(payload)-1} unchanged vectors",flush=True)
def make_export_friendly(model):
 def rms_norm(module,values):
  dims=tuple(range(values.ndim-len(module.normalized_shape),values.ndim))
  normalized=values*torch.rsqrt(values.square().mean(dim=dims,keepdim=True)+module.eps)
  return normalized*module.weight if getattr(module,"weight",None) is not None else normalized
 for module in model.modules():
  if "rmsnorm" in module.__class__.__name__.lower() and hasattr(module,"normalized_shape"):
   module.forward=MethodType(rms_norm,module)
def strip_intermediate_value_info(path):
 graph=onnx.load(str(path))
 removed=len(graph.graph.value_info)
 del graph.graph.value_info[:]
 onnx.save(graph,str(path))
 print(f"Removed {removed} stale intermediate shape annotations from {path.name}",flush=True)

def freeze_export_rope(model):
 # NaFlex's eager RoPE builder converts tensor grid sizes to Python ints and
 # traces a second concatenated axis. The audio tower uses index-grid RoPE:
 # precompute the exact 8x188 grid once, then broadcast it over the fixed
 # masked token sequence. Valid patches retain identical coordinates at
 # every sample length; patch_valid still controls attention and pooling.
 vit=model.audio.encoder.vit
 grid=(128//PATCH_SIZE,MAX_TIME_PATCHES)
 rope=vit.rope.get_embed(shape=grid,dtype=torch.float32)
 expected=grid[0]*grid[1]
 if rope.shape[0]!=expected:
  raise RuntimeError(f"Unexpected CLAP2 RoPE grid: {tuple(rope.shape)} for {grid}")
 vit.register_buffer("_clap_export_rope",rope.reshape(1,1,expected,-1),persistent=False)
 def fixed_rope(self,x,patch_coord):
  if x.shape[1]-self.num_prefix_tokens!=expected:
   raise RuntimeError(f"Unexpected CLAP2 token count for frozen RoPE: {x.shape[1]}")
  return self._clap_export_rope.to(device=x.device,dtype=x.dtype).expand(x.shape[0],-1,-1,-1)
 vit._generate_rope_naflex=MethodType(fixed_rope,vit)
 print(f"Using exact fixed-grid RoPE {grid} with dynamic patch_valid mask",flush=True)

def validate_dynamic(model,path,dim):
 try:
  session=ort.InferenceSession(str(path),providers=["CPUExecutionProvider"])
 except Exception:
  graph=onnx.load(str(path)).graph
  shapes={}
  for info in list(graph.input)+list(graph.value_info)+list(graph.output):
   shapes[info.name]=[d.dim_value if d.HasField("dim_value") else d.dim_param for d in info.type.tensor_type.shape.dim]
  producers={output:node for node in graph.node for output in node.output}
  for node in graph.node:
   if node.name.endswith("/audio/encoder/vit/Concat_4") or node.name=="/audio/encoder/vit/Concat_4":
    attrs={a.name:onnx.helper.get_attribute_value(a) for a in node.attribute}
    details=[]
    for name in node.input:
     producer=producers.get(name)
     upstream=[]
     if producer:
      for parent_name in producer.input:
       parent=producers.get(parent_name)
       upstream.append((parent_name,parent.op_type if parent else None,parent.name if parent else None,list(parent.input) if parent else None))
     details.append((name,producer.op_type if producer else None,producer.name if producer else None,list(producer.input) if producer else None,upstream))
    print(f"ONNX target concat: axis={attrs}, inputs={details}, outputs={list(node.output)}",flush=True)
  raise
 inputs=session.get_inputs()
 if len(inputs)!=1 or inputs[0].name!="audio" or len(inputs[0].shape)!=2:
  raise RuntimeError(f"Bad ONNX input signature: {[(x.name,x.shape) for x in inputs]}")
 if isinstance(inputs[0].shape[0],int): raise RuntimeError(f"ONNX batch axis is fixed: {inputs[0].shape}")
 if isinstance(inputs[0].shape[1],int): raise RuntimeError(f"ONNX sample axis is fixed: {inputs[0].shape}")
 outputs=session.get_outputs()
 if len(outputs)!=1 or outputs[0].name!="audio_embedding" or len(outputs[0].shape)!=2:
  raise RuntimeError(f"Bad ONNX output signature: {[(x.name,x.shape) for x in outputs]}")
 if isinstance(outputs[0].shape[0],int): raise RuntimeError(f"ONNX output batch axis is fixed: {outputs[0].shape}")
 reference=AudioOnly(model.model,model.cfg,pad_to_max=False).eval()
 vit=model.model.audio.encoder.vit
 patched_rope=vit._generate_rope_naflex
 original_rope=vit._soundprint_original_rope
 for seconds in (1,6,20,MAX_SECONDS):
  batch=2 if seconds==1 else 1
  audio=torch.randn((batch,seconds*SAMPLE_RATE),generator=torch.Generator().manual_seed(seconds))*0.05
  with torch.inference_mode():
   expected=model(audio).cpu()
   vit._generate_rope_naflex=original_rope
   unpadded=reference(audio).cpu()
   vit._generate_rope_naflex=patched_rope
  reference_cos=F.cosine_similarity(expected,unpadded,dim=-1).min().item()
  if reference_cos<0.999:
   raise RuntimeError(f"{seconds}s coordinate-gather RoPE changed model semantics (cosine={reference_cos:.6f})")
  actual=session.run(["audio_embedding"],{"audio":audio.numpy()})[0]
  if actual.shape!=(batch,dim) or not torch.isfinite(torch.from_numpy(actual)).all():
   raise RuntimeError(f"Invalid {seconds}s ONNX output for batch {batch}: {actual.shape}")
  cosine=F.cosine_similarity(expected,torch.from_numpy(actual),dim=-1).min().item()
  if cosine<0.98: raise RuntimeError(f"{seconds}s batch-{batch} ONNX parity failed: cosine={cosine:.5f}")
  print(f"Validated {seconds}s dynamic input at batch {batch}; ONNX cosine={cosine:.5f}, masked-grid cosine={reference_cos:.5f}",flush=True)
def patch_dynamic_rope(model):
 vit=model.audio.encoder.vit
 rope=vit.rope
 if vit.rope_is_mixed:
  raise RuntimeError("CLAP2 export requires axial, non-mixed RoPE")
 if getattr(rope,"grid_type",None)!="index" or getattr(rope,"ref_feat_shape",None) is not None:
  raise RuntimeError("Coordinate-gather RoPE requires index coordinates without reference-grid rescaling")
 original=vit._generate_rope_naflex
 def gather_rope(self,x,patch_coord):
  # The stock NaFlex implementation loops over tensor-derived grid sizes.
  # Precompute the index-grid embedding once, then gather by each patch's
  # explicit (frequency,time) coordinates. This keeps sequence length dynamic.
  base=self.rope.get_embed(shape=[MAX_FREQ_PATCHES,MAX_TIME_PATCHES],dtype=x.dtype)
  indices=patch_coord[...,0].to(torch.long)*MAX_TIME_PATCHES+patch_coord[...,1].to(torch.long)
  selected=base.index_select(0,indices.reshape(-1))
  return selected.reshape(patch_coord.shape[0],patch_coord.shape[1],-1).unsqueeze(1)
 vit._soundprint_original_rope=original
 vit._generate_rope_naflex=MethodType(gather_rope,vit)
 print("Installed dynamic coordinate-gather RoPE (index grid)",flush=True)

def main():
 if "--embeddings-only" in sys.argv[1:]:
  export_mood_embeddings_only()
  return
 MODEL_DIR.mkdir(parents=True,exist_ok=True); MOOD_PATH.parent.mkdir(parents=True,exist_ok=True)
 print(f"Loading {MODEL_ID} through official OpenCLIP API",flush=True)
 model,_=open_clip.create_model_from_pretrained(f"hf-hub:{MODEL_ID}"); model=model.cpu().eval()
 tokenizer=open_clip.get_tokenizer(f"hf-hub:{MODEL_ID}")
 cfg=AudioNaFlexCfg.from_clip_audio_cfg(model.audio.cfg); audio_model=AudioOnly(model,cfg).eval()
 patch_dynamic_rope(model)
 make_export_friendly(model)
 freeze_export_rope(model)
 print(f"Audio config: n_mels={cfg.n_mels}, patch_freq={cfg.patch_freq}, patch_time={cfg.patch_time}, in_chans={cfg.in_chans}, patch_dim={cfg.patch_dim}",flush=True)
 encoder=getattr(getattr(getattr(model,"audio",None),"encoder",None),"vit",None)
 patch_embed=getattr(encoder,"patch_embed",None)
 print(f"Encoder patch geometry: vit_type={type(encoder).__name__}, pos_embed_type={getattr(encoder,'pos_embed_type',None)}, rope_type={type(getattr(encoder,'rope',None)).__name__}, rope_grid={getattr(getattr(encoder,'rope',None),'grid_type',None)}, rope_pixels={getattr(getattr(encoder,'rope',None),'in_pixels',None)}, rope_feat_shape={getattr(getattr(encoder,'rope',None),'feat_shape',None)}",flush=True)
 print(f"Encoder embeds type: {type(getattr(encoder,'embeds',None)).__name__}, num_prefix_tokens={getattr(encoder,'num_prefix_tokens',None)}, cls_token_shape={getattr(getattr(encoder,'cls_token',None),'shape',None)}, reg_token_shape={getattr(getattr(encoder,'reg_token',None),'shape',None)}",flush=True)
 example=torch.zeros((1,6*SAMPLE_RATE),dtype=torch.float32)
 torch.onnx.export(audio_model,(example,),str(FP32_PATH),input_names=["audio"],output_names=["audio_embedding"],
  dynamic_axes={"audio":{0:"batch",1:"samples"},"audio_embedding":{0:"batch"}},
  opset_version=17,do_constant_folding=True,dynamo=False)
 strip_intermediate_value_info(FP32_PATH)
 vectors=encode_text_rows(model,tokenizer,[item[3] for item in MOODS]); dim=len(vectors[0])
 onnx.checker.check_model(str(FP32_PATH))
 print("Validating unquantized ONNX in ONNX Runtime",flush=True)
 validate_dynamic(audio_model,FP32_PATH,dim)
 quantize_dynamic(str(FP32_PATH),str(INT8_PATH),weight_type=QuantType.QInt8)
 strip_intermediate_value_info(INT8_PATH)
 onnx.checker.check_model(str(INT8_PATH))
 print("Validating quantized ONNX in ONNX Runtime",flush=True)
 validate_dynamic(audio_model,INT8_PATH,dim); FP32_PATH.unlink()
 payload=[{"id":item[0],"label":item[1],"category":item[2],"prompt":item[3],"vector":vector} for item,vector in zip(MOODS,vectors,strict=True)]
 MOOD_PATH.write_text(json.dumps(payload,indent=2)+"\n",encoding="utf-8")
 digest=hashlib.sha256(INT8_PATH.read_bytes()).hexdigest(); SHA_PATH.write_text(digest+"\n",encoding="ascii")
 print(f"CLAP2 ONNX SHA-256: {digest}; size={INT8_PATH.stat().st_size:,} bytes",flush=True)
if __name__=="__main__": main()



