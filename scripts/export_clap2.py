#!/usr/bin/env python3
"""Export CLAP2-S audio ONNX and all 36 categorized Soundprint vibe embeddings."""
from __future__ import annotations
import hashlib,json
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
MOODS=[
 ("rainy_night_drive","Rainy Night Drive","Late Night","Nocturnal downtempo, synthwave, atmospheric R&B or moody electronic music with a slow-to-midtempo steady beat, restrained kick and snare, rounded sub-bass, hazy analog pads, distant shimmering textures and spacious reverb. Reflective minor-key rain-soaked night-drive atmosphere: moving and cinematic but subdued, never a peak-time club drop.") ,
 ("3_am_overthinking","3 AM Overthinking","Late Night","Intimate, vulnerable bedroom pop, confessional alternative R&B or sparse indie centered on close-miked expressive vocals, restless lyrical phrasing, soft guitar or electric piano, delicate reverb and minimal percussion. Feels private, sleepless and caught in repetitive thoughts; emotionally exposed rather than cinematic, danceable or aggressively sad.") ,
 ("midnight_city_neon","Midnight City Neon","Late Night","Sleek nocturnal electronic, retrowave, synth-pop or deep house with repeating sequenced arpeggios, pulsing synth bass, glassy neon-like leads, crisp electronic drums and a consistent midtempo pulse. Polished urban motion after dark, more rhythmic and luminous than sleepy ambient music or intimate slow-jam R&B.") ,
 ("afterhours_lounge","Afterhours Lounge","Late Night","Sophisticated late-night lounge, mellow jazz, downtempo nu-disco or refined chillout with warm Rhodes piano, brushed or restrained percussion, rounded upright or electric bass, muted trumpet or saxophone colors and spacious relaxed arrangements. Elegant, unhurried and urbane; instrumental lounge atmosphere rather than vocal-led sensual slow-jam R&B.") ,
 ("highway_cruise","Highway Cruise","Late Night","Open-road driving music with clear forward momentum: mid-to-up-tempo indie rock, melodic pop, alternative rock or driving electronic production, steady full-kit drums, propulsive bass, bright guitar or synth hooks and expansive memorable choruses. Feels like distance, motion and freedom, not sleepy night ambience or aggressive gym music.") ,
 ("windows_down_sunset","Windows Down Sunset","Late Night","Carefree warm-weather pop, melodic hip-hop, Afrobeats or sunny indie groove with bright clean guitar, buoyant syncopated bass, light crisp drums, warm major-key chords and relaxed catchy vocal hooks. Breezy, playful golden-sunset energy; lighter and more easygoing than a dramatic highway anthem or peak-time dance track.") ,
 ("main_character_walk","Main Character Walk","Main Character","Stylish self-assurance and unmistakable swagger in pop, hip-hop, R&B or indie: a memorable hook, strutting midtempo rhythm, bold controlled bassline, polished rhythmic production and charismatic assured vocals. Confident and cinematic without needing anger, extreme speed, distorted guitars or maximum workout intensity.") ,
 ("villain_arc","Villain Arc","Main Character","Ominous, menacing dark trap, industrial electronic, cinematic orchestral or tense alternative music with minor-key harmony, cold restrained or threatening vocals, ominous low synths, sparse hard percussion, dissonant textures and shadowy distorted bass. Controlled menace and dramatic tension, not triumphant motivation or celebratory workout hype.") ,
 ("gym_beast_mode","Gym Beast Mode","Main Character","High-adrenaline training music across hard-driving hip-hop, trap, drill, hard rock or intense electronic: forceful motivational rap or vocals, pounding kick and snare, assertive bass, relentless rhythmic momentum and strong dynamic impact. Built to push through hard sets; energetic and physical, not merely dark, angry or party-focused.") ,
 ("pre_game_hype","Pre-Game Hype","Main Character","Explosive crowd-raising hip-hop, EDM, pop-rap or club music with chantable hooks, shouted group vocals, big build-ups, booming drops, punchy drums and a celebratory hands-up atmosphere. Sounds communal and anticipatory, like rallying before a big event, more party-and-crowd focused than solitary training music.") ,
 ("unstoppable","Unstoppable","Main Character","Triumphant resilient anthemic rock, hip-hop, pop or epic cinematic music with soaring melodic hooks, rising chord progressions, huge punchy drums and determined uplifting vocals. The emotional center is overcoming setbacks, confidence and victory; inspiring and powerful rather than menacing, bitter or purely aggressive.") ,
 ("boss_mode","Boss Mode","Main Character","Composed authority in luxury hip-hop, sleek contemporary R&B or polished minimal pop with calm assertive delivery, crisp hi-hats, deep rounded 808 bass, spacious restrained production and an unhurried powerful groove. Self-possessed, controlled and successful; confident without high-speed hype, shouting or anger.") ,
 ("sunday_morning_coffee","Sunday Morning Coffee","Chill","Gentle warm acoustic folk, soft soul, mellow indie or understated singer-songwriter music with fingerpicked guitar, tender piano, subtle brushed percussion, organic room tone and relaxed human vocals. Peaceful, familiar and softly sunlit with an unhurried morning feeling; not dramatic heartbreak or sleepy drone ambience.") ,
 ("golden_hour","Golden Hour","Chill","Warm dreamy indie pop, soft alternative pop or melodic chill electronic with glowing sustained chords, shimmering guitar or synth textures, gentle midtempo rhythm, nostalgic melodic hooks and soft expressive vocals. Song-like, warm and reflective like a sunset; more melodic and rhythmic than pure ambient soundscapes.") ,
 ("cloud_nine","Cloud Nine","Chill","Airy weightless dream-pop, ethereal pop or ambient electronic with floating layered vocals, lush long reverb, soft heavenly pads, delicate shimmering textures and a blissful euphoric lift. Light, spacious and glowing rather than beat-heavy, bass-driven or built around a forceful dance groove.") ,
 ("lo_fi_chill","Lo-Fi Chill","Chill","Relaxed instrumental lo-fi hip-hop and beat tapes built from dusty sampled drums, soft swung kick and snare, warm electric-piano or jazz chords, mellow bass, subtle tape hiss or vinyl texture and a repetitive laid-back study groove. Beat-led and understated, not fully ambient or high-energy hip-hop.") ,
 ("cozy_rainy_window","Cozy Rainy Window","Chill","Quiet comforting acoustic, soft piano, mellow indie or gentle ambient music for staying indoors: delicate guitar or piano, warm sustained strings, soft restrained percussion, intimate low-volume vocals or instrumental passages and natural recording texture. Sheltered, tender and calm rather than dramatic heartbreak or dark tension.") ,
 ("beach_and_poolside","Beach & Poolside","Chill","Sunny tropical pop, dancehall, Afrobeats, amapiano or relaxed house with syncopated hand percussion, shakers, buoyant bass, bright marimba or clean guitar, easy rhythmic vocals and a relaxed vacation bounce. Warm and danceable without the hard drops, pounding intensity or huge builds of peak-time club music.") ,
 ("deep_focus","Deep Focus","Focus","Low-distraction instrumental ambient, minimal electronic or modern classical music for sustained concentration: stable dynamics, subtle repeating pulse, restrained harmonic movement, soft textures and no prominent vocals, sharp transitions or attention-grabbing drops. Designed to sit behind work without demanding attention or pushing high energy.") ,
 ("code_and_grind","Code & Grind","Focus","Instrumental synthwave, minimal techno, dark electronic or precise instrumental hip-hop with repeating arpeggios, crisp programmed rhythm, pulsing bass and consistent mechanical momentum. Focused and propulsive for long work sessions; more rhythmic and energetic than ambient concentration music, without distracting vocal hooks.") ,
 ("pure_instrumental","Pure Instrumental","Focus","Clearly instrumental music with no intelligible singing, spoken words or vocal samples: piano, guitar, strings, orchestra, jazz ensembles, electronic synthesizers, soundtrack cues or instrumental beats all qualify. The defining feature is the absence of vocals, regardless of genre, tempo, mood, acoustic or electronic production.") ,
 ("classical_and_piano","Classical & Piano","Focus","Acoustic classical composition led by solo piano, chamber strings, string quartet or full orchestra, with expressive dynamics, composed melodic development and natural instrument timbre. Includes delicate piano pieces and dramatic orchestral passages; traditional composed instrumentation rather than modern electronic beats or pop production.") ,
 ("ambient_drift","Ambient Drift","Focus","Spacious slowly evolving ambient soundscapes made from sustained synthesizer drones, soft evolving textures, distant atmospheric tones and gradual harmonic shifts. Little or no percussion, no strong beat, no prominent pulse and no conventional verse-chorus structure; immersive and textural rather than song-driven.") ,
 ("sleep_and_wind_down","Sleep & Wind Down","Focus","Very quiet ultra-slow lullaby-like ambient music, delicate solo piano or soft acoustic instrumentals with sparse gentle notes, warm soft pads, minimal dynamic changes and no drums or sharp transients. Specifically soothing and sleep-oriented, quieter and simpler than general ambient drift or reflective ballads.") ,
 ("heartbreak_ballad","Heartbreak Ballad","Feels","Vocal-led slow emotional ballad about romantic loss, separation or a broken relationship, with raw expressive singing, aching melodic phrases, tender piano or acoustic guitar, restrained drums and vulnerable intimate production. The defining emotion is relationship heartbreak, not general melancholy or nostalgic reflection.") ,
 ("nostalgic_throwback","Nostalgic Throwback","Feels","Warm sentimental pop, R&B, hip-hop or rock with recognizable retro production cues, familiar drum sounds, memorable melodic hooks, yearning vocals and an affectionate sense of looking back. The defining quality is fond memory and throwback sonics, not simply sadness, vintage instrumentation alone or heartbreak.") ,
 ("sad_and_rainy","Sad & Rainy","Feels","Melancholic slow-to-midtempo indie, alternative R&B, acoustic pop or subdued hip-hop with minor-key harmony, restrained drums, wistful melodies, subdued or vulnerable vocals and a heavy reflective emotional tone. General sadness and introspection, not necessarily a breakup story, dark menace or sleepy ambient music.") ,
 ("euphoric_rush","Euphoric Rush","Feels","Emotionally ecstatic dance, trance, progressive house, uplifting electronic or soaring pop with rising synth layers, accelerating builds, bright major-key release, expansive vocal hooks and a powerful hands-in-the-air climax. Joyful emotional release and exhilaration, not aggression, menace or ordinary upbeat background music.") ,
 ("bittersweet","Bittersweet","Feels","Midtempo indie, alternative pop or melodic R&B that deliberately combines bright or buoyant instrumentation with wistful minor-key harmony, yearning vocals and tender melancholy. Warmth and sadness coexist in the same song; neither pure celebration nor deep heartbreak dominates.") ,
 ("dark_and_broody","Dark & Broody","Feels","Shadowy tense alternative R&B, post-punk, dark pop or moody electronic music with deep bass, restrained sparse drums, minor-key atmosphere, low-register or brooding vocals and unresolved tension. Ominous and introspective rather than overtly threatening villain music, metal aggression or high-energy workout tracks.") ,
 ("late_night_randb","Late Night R&B","Groove","Silky vocal-led slow-jam R&B, neo-soul or smooth contemporary soul with intimate romantic delivery, layered harmonies, deep warm sub-bass, crisp restrained snare, subtle syncopation and a sensual relaxed pocket. Focuses on soulful vocals and groove rather than instrumental jazz-lounge atmosphere or club drops.") ,
 ("afro_and_amapiano_groove","Afro & Amapiano Groove","Groove","Rhythmic Afrobeats, amapiano or Afro-house built around syncopated percussion, shakers, buoyant bass, rolling amapiano log-drum patterns, bright piano stabs and infectious polyrhythmic bounce. Groove and rhythmic interplay lead the track rather than giant EDM drops, rock guitars or straight four-on-the-floor pounding.") ,
 ("club_and_festival","Club & Festival","Groove","Peak-time electronic dance music, house, techno, EDM or festival pop with a strong four-on-the-floor kick, driving bassline, bright synth leads, rising build-ups, impactful drops and large-room crowd energy. Dancefloor momentum and production impact are central, more intense and drop-focused than relaxed tropical grooves.") ,
 ("feel_good_singalong","Feel-Good Singalong","Groove","Bright joyful catchy pop, pop-rock or feel-good soul with an instantly memorable uplifting chorus, clear melodic vocals, clapping or stomping rhythm, buoyant drums and warm major-key energy. Built to sing along with friends and feel good, not simply to dance to a club beat or chase aggression.") ,
 ("acoustic_unplugged","Acoustic Unplugged","Groove","Organic stripped-back acoustic performance with natural expressive vocals, strummed or fingerpicked acoustic guitar, piano or other clearly acoustic instruments, minimal light percussion, audible room ambience and live-session intimacy. Deliberately human and unpolished rather than glossy full-band pop or electronic production.") ,
 ("heavy_and_aggressive","Heavy & Aggressive","Groove","Aggressive high-intensity music across hard rap, drill, trap, aggressive hip-hop, metal, hard rock and industrial electronic: forceful or shouted vocals, hard-hitting drums, distorted or overdriven bass, heavy riffs, tense dissonance and confrontational rhythmic delivery. Includes intense rap verses as well as heavy guitars; aggression and impact matter more than genre, and fast tempo alone is not enough.") ,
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
 with torch.inference_mode(): text_features=model.encode_text(tokenizer([item[3] for item in MOODS]),normalize=True)
 if hasattr(text_features,"pooler_output"): text_features=text_features.pooler_output
 elif hasattr(text_features,"text_embeds"): text_features=text_features.text_embeds
 elif isinstance(text_features,(tuple,list)): text_features=text_features[0]
 vectors=normalize_rows(text_features); dim=len(vectors[0])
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
