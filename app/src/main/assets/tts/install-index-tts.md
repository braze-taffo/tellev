# 提示词：IndexTTS-2.5 本地部署 + OpenAI 兼容 TTS 服务（Windows）

你是 Windows 原生部署工程师。目标：在这台 Windows 电脑上从零安装 IndexTTS-2.5，并搭好 OpenAI 兼容的本地 TTS HTTP 服务（默认端口 **8092**），做到服务能启动、能合成中文 wav、客户端能通过 `GET /v1/audio/voices` 和 `POST /v1/audio/speech` 正常使用。

执行方式：**不要进入计划模式，直接动手**；只有高风险操作（防火墙规则、注册表、删除文件）先向用户确认；不要擅自 git commit。

## 0. 环境与硬性约束
- Windows 原生，不用 WSL2 / Docker / vLLM。
- NVIDIA 显卡（16GB 显存为参考；先跑 `nvidia-smi` 确认显卡、驱动和显存，记录实际值，显存小于 8GB 时提醒用户并继续）。目标依赖 torch 2.8.0+cu128（已在 RTX 5080 sm120 上验证）；驱动需支持 CUDA 12.8+。
- 用 `uv` 建独立 `.venv`，CPython **3.11.13**；不要用系统 Python（版本号可能相同但环境不同，装错就白装）。若本机没有 `uv`，先帮用户安装 uv（如 `winget install astral-sh.uv` 或官方安装脚本），并把 uv 的实际路径记下来。
- 默认项目目录：`%USERPROFILE%\voice\index_tts`（用户另有指定就用用户指定）。目录保持 ASCII 短路径，避免中文和空格。下文都写 `<INDEX_DIR>`，执行时替换成实际绝对路径。
- 网络：GitHub / HuggingFace 直连不稳时走用户本机代理（先询问用户是否已有代理及地址，设置 `HTTPS_PROXY`）；ModelScope 直连通常很快；服务运行时**不联网**。
- 与其他服务隔离：不动工作目录以外的 `.venv` / 端口 / 模型目录。先确认 8092 没被占用；被占用就告知用户并协助确认是否已有旧服务。
- 禁止：`uv sync`、`uv run`、deepspeed、flash-attn / accel、triton、webui、xformers、删除 uv 的 Python 目录。
- 所有 Python 命令一律用 `<INDEX_DIR>\.venv\Scripts\python.exe`。

## 1. 代码
- 项目根：`<INDEX_DIR>`。
- 浅克隆 `https://github.com/index-tts/index-tts`，`main` 分支（参考版本 commit `d9e41aa`；hash 变了就记录新 hash 并继续）。
- 保持 `pyproject.toml` / `uv.lock` 原样，不要改。
- 目录：`checkpoints/`、`checkpoints/hf_cache/`、`examples/`、`.venv/`、`voices/`。

## 2. Python 环境
```bash
cd <INDEX_DIR>
uv venv --python 3.11.13 .venv
uv export --frozen --no-hashes --no-emit-project --no-dev -o requirements.lock.txt
uv pip install --python .venv/Scripts/python.exe -r requirements.lock.txt --index-url https://pypi.org/simple --extra-index-url https://mirror.nju.edu.cn/pytorch/whl/cu128 --index-strategy unsafe-best-match
uv pip install --python .venv/Scripts/python.exe -e . --no-deps
uv pip install --python .venv/Scripts/python.exe fastapi uvicorn
```
- 注意：`uv venv` 使用的 Python 解释器由 uv 管理（通常在用户 AppData 下的 `uv\python\cpython-3.11.13-...` 目录），这个目录**不能删**，删了 `.venv` 报废。`UV_CACHE_DIR`（若设置了自定义缓存目录）可整目录删。
- 需要代理时用 `HTTPS_PROXY` 环境变量或 `uv` 的 `-x` 参数。
- 不装 `python-multipart`（没有表单/上传接口）。

验证：
```bash
.venv\Scripts\python.exe -c "import torch, torchaudio, transformers; print(torch.__version__, torchaudio.__version__, transformers.__version__); print(torch.cuda.is_available(), torch.cuda.get_device_capability())"
```
期望：`2.8.0+cu128`、`2.8.0+cu128`、`4.52.1`、`True`、能力 (12,0)（其他显卡按实际能力记录）。CUDA 不可用先查驱动和 CUDA 版本再继续。

## 3. 模型权重
主模型（ModelScope：`IndexTeam/IndexTTS-2.5`）下载到 `<INDEX_DIR>/checkpoints/`，必须包含：
- `config.yaml`、`gpt.pth`（约 3259.6MB）、`s2mel.pth`（约 414.9MB）、`codec.pth`（约 607.3MB）、`feat1.pt`（spk_matrix）、`feat2.pt`（emo_matrix）、`wav2vec2bert_stats.pt`、`multilingual_zh_ja_yue_char_del.tiktoken`、`qwen0.6bemo4-merge/`（11 个文件，约 1.2GB，默认启用）

辅助模型（`checkpoints/hf_cache/`）：
- `w2v-bert-2.0/`：`config.json`、`preprocessor_config.json`、`model.safetensors`（2322MB）。来源 ModelScope `AI-ModelScope/w2v-bert-2.0`。不要使用 `conformer_shaw.pt`。
- `campplus_cn_common.bin`（28MB）。来源 ModelScope `iic/speech_campplus_sv_zh-cn_16k-common`。最终路径必须是 `checkpoints/hf_cache/campplus_cn_common.bin`。
- `bigvgan/`：`config.json` + `bigvgan_generator.pt`（449MB）。来源 HuggingFace `nvidia/bigvgan_v2_22khz_80band_256x`（ModelScope 没有，需要代理）。

下载方式：优先 ModelScope CLI（`.venv\Scripts\modelscope.exe`），HF 资源走代理 + `hf download`。不要混用半截文件；断了就续传或整目录重下。下载后逐项检查存在与大小并记录。

## 4. 最小推理测试（先确认引擎可用，再写服务）
写一个临时脚本 `_install_test.py`（用完删除）：
```python
from indextts.infer_v2_5 import IndexTTS2
tts = IndexTTS2(
    cfg_path="checkpoints/config.yaml",
    model_dir="checkpoints",
    use_bf16=True,
    use_cuda_kernel=False,
    use_deepspeed=False,
    use_accel=False,
    use_torch_compile=False,
    use_qwen_emo=True,
)
print("device:", tts.device)
print("qwen:", tts.qwen_emo.inference("你好，今天过得怎么样？"))
tts.infer(
    spk_audio_prompt="examples/voice_01.wav",
    text="你好，这是安装测试。",
    output_path="_install_test.wav",
    lang="ZH",
    verbose=True,
)
```
验收：
- 模型加载成功，`device=cuda:0`，显存约 4.9GB（不含 Qwen）/ 6.1GB（含 Qwen）。
- `qwen_emo.inference` 返回 8 维 dict（顺序 [高兴,愤怒,悲伤,害怕,厌恶,忧郁,惊讶,平静]）。
- `_install_test.wav` 存在可播放，时长约 2~4 秒。
- 测完删除临时脚本和测试 wav。

## 5. OpenAI 兼容 HTTP 服务

### 5.1 文件结构
- `api_server.py`：配置、FastAPI、路由、基础校验/清洗、音色扫描与路径解析、缓存、错误处理。顶部 docstring 即接口契约，改契约必须同步它。
- `engine_adapter.py`：`load_engine` / `synthesize` / `clear_voice_cache`（可选 `detect_emotion`）。所有参数带安全默认值与 None 兜底；单独脚本也能 import 使用。
- `start_api.bat`：启动脚本（规格见 5.5）。
- 可选 `api-auto-start.bat` / `api-auto-start-clear.bat`：登录自启/卸载（注册表 HKCU Run 方案）。
- `voices/`：放 `.wav` 参考音色（支持多级子目录）；可放一两个示例音色用于测试，并提示用户自行添加音色。
- 同步更新项目 `CLAUDE.md`（如有）记录接口契约。

### 5.2 HTTP 契约（必须完全一致）

`GET /v1/audio/voices`
- 递归扫描 `voices/` 下所有 `.wav`（支持多级子目录），返回 `{"voices": [...]}`，元素为相对 POSIX 路径。
- 跳过 `.` 开头文件/目录、符号链接；后缀不区分大小写；按路径排序；运行中增删改立即生效。

`GET /v1/models`
- 返回 `{"object":"list","data":[{"id":"<MODEL_ID>","object":"model","voices":[...]}],"voices":[...]}`；`MODEL_ID` 从配置读取（如 `indextts-2.5`）。
- `data[].voices` 与顶层 `voices` 同一份数据，兼容按 OpenAI 形状拉取的客户端。

`POST /v1/audio/speech`
- 200 返回 `audio/wav` 字节流（**不是 JSON/base64**）。
- 响应头：`X-Lang`、`X-Cache: hit|miss`、`Content-Disposition: inline; filename="speech.wav"`。
- 输出采样率：统一 22050Hz 单声道 16bit PCM（IndexTTS 原生就是 22050，天然一致）。
- 请求 JSON：
  - `input`（必填 string）：只做空值/超长（默认 2000）校验与基础清洗（换行→空格、去 emoji 与装饰符、空白合并；`*#~<>|_` 删除，`[]{}` 换成空格；**绝不删/改半角括号 `(` `)`**，也不要把半角归一成全角）；清洗后空→400；超长→400。
  - `voice`（必填 string）：`voices/` 内相对路径，允许子目录；可省略 `.wav`；大小写不敏感；`\` 自动转 `/`；严格防路径穿越（只接受相对路径，拒绝绝对路径/盘符/`..`；空段/`.` 段直接忽略归一而非 400；解析后 `resolve()` 必须仍在 `voices/` 内）；不存在→404，message 带可用列表。
  - `emotion`（可选 0~1；**缺省/null → 0.6**；bool/非数字/越界→400）：映射到引擎情绪强度，见 5.3 决策 2。
  - `model` / `response_format` / `speed` / `lang` 等字段接受并忽略；未知字段一律忽略（不报 422）。IndexTTS 没有生成参数透传（速度/质量旋钮被引擎写死）。
  - **客户端砍参数的最小请求兜底**：客户端可能只发 `{input, voice}`，或带 `model` / `response_format` / `speed` / `Authorization: Bearer local` 等字段。所有可选字段缺省或 null 都必须直接 200，由服务端给默认值：emotion→0.6、lang→自动检测、`API_KEY` 为空时 Bearer 不校验。缺省字段绝不可导致 400/422。
- 语言自动检测（无 `lang` 参数）：阿拉伯字符→`ar`、假名→`ja`、汉字→`zh`、`ñ/¿/¡`/西语重音→`es`、否则 `en`。IndexTTS 用 `lang` 参数传 `ZH`/`EN`/`JA` 等引擎值，不支持的语种回退 `ZH`。
- 错误体统一 OpenAI 风格：
  `{"error":{"message":...,"type":"invalid_request_error|server_error","param":null,"code":<status>},"detail":<同 message>}`
  覆盖 400/401/404/405/500/503；`RequestValidationError`→400；`StarletteHTTPException` 处理器覆盖路由级 404/405。
- 可选 Bearer 鉴权：`API_KEY` 为空=不校验；非空则要求 `Authorization: Bearer <key>`，失败 401 + `WWW-Authenticate: Bearer`。默认 `API_KEY=""`。
- CORS 全开：`allow_origins=["*"]`、`allow_methods=["*"]`、`allow_headers=["*"]`、`allow_credentials=False`（不要 `True` + `"*"`，浏览器会拒绝）。
- 没有音色上传接口：`POST /v1/audio/voices` → 405。
- 模型未就绪 → 503。
- **响应头禁止非 ASCII**：中文音色名不放响应头，不加 `X-Voice-Id`，`Content-Disposition` 文件名用 ASCII。

### 5.3 Adapter 接口与 IndexTTS 决策
- `load_engine()`：加载模型，就绪后打印 `[api] model ready on cuda:0`。
- `synthesize(text, voice_path, emotion, lang, prompt_text=None) -> (sr, np.ndarray)`：返回引擎**原始采样率**与波形；IndexTTS 引擎返回 int16，服务层统一处理。
- **服务层 `_pcm_to_wav_bytes` 必须按 dtype 归一**：float32 →（重采样）→ clip[-1,1] → `×32767` 转 int16；int16 直通（要重采样先转 float32）。**禁止对 float32 直接 `astype(np.int16)`**——会把 [-1,1] 截成全 0/±1，输出几乎静音。
- `detect_emotion(text) -> list | None`：IndexTTS 支持，由 adapter 在 `synthesize` 内部调用，api_server 不直接调。
- `clear_voice_cache()`：voice 文件被替换时清引擎内部缓存 + adapter 侧缓存 + `torch.cuda.empty_cache()`。

IndexTTS-2.5 的引擎决策（已定，按此实现）：
1. **前导半角 `(...)`：strip**。只剥离开头第一个英文半角括号前缀后只念正文；它不是风格指令，是舞台指示。注意：正文中间出现的半角括号不剥离、原样送引擎、可能被念出来；全角 `（）` 不处理。
2. **emotion：支持**。`emotion=0` 跳过 QwenEmotion（最快）；`emotion>0` 先识别 8 维情绪向量再 `emo_alpha=emotion` 缩放传引擎；qwen 未加载/识别异常回退纯参考音频，不 503；text→vec 结果缓存 LRU 512。**引擎缺陷**：全 0 情绪向量时引擎会追加第 9 个 `calm` 键，下游 8 行矩阵广播失败——adapter 层截回前 8 维。
3. **生成参数：无**。速度/质量旋钮被引擎写死（`diffusion_steps=25`、`inference_cfg_rate=0.7` 是 `infer_v2_5.py` 里写死的，不是 `infer()` 入参），HTTP 层不透传生成参数；请求里的未知字段忽略即可。
4. **参考转写：不支持**（`infer()` 无 `prompt_text` 入参），`.txt` 机制不适用。
5. **引擎内部缓存 API**：无统一缓存 API，adapter 手工清 7 个字段（`cache_spk_cond` / `cache_s2mel_style` / `cache_s2mel_prompt` / `cache_spk_audio_prompt` / `cache_emo_cond` / `cache_emo_audio_prompt` / `cache_mel`，用 `hasattr` 兼容引擎版本增减）+ `torch.cuda.empty_cache()`。
6. **输出采样率**：原生 22050，`TARGET_SR=22050`，统一走 float32 → clip → int16 的路径（不触发重采样）。
7. **启动预热：不做**（首个 voice 编码仅 ~1s、冷启动 9~30s 已可接受；lifespan 只 load_engine）。
8. **多段 `(...)`：不支持**（strip 模式无多段概念；strip 只剥离开头第一个括号，正文中其它半角括号原样透传给引擎）。

### 5.4 缓存与并发
- 结果缓存 key 必须包含：`(engine_id, voice 相对路径, voice mtime_ns, size, 清洗后 text, lang, emotion)`。`engine_id` 用 `indextts-2.5` 之类常量，换模型版本时整体失效；mtime/size 保证音色文件被替换后不返回旧音频。
- LRU 32（内存够可 64）；命中 ~几 ms，`X-Cache: hit`。
- voice 文件被原地替换（mtime/size 变）时触发 `clear_voice_cache()`。
- GPU 推理用 `threading.Lock` 串行（api_server 外层锁 + adapter 内层锁两层互不冲突）。

### 5.5 Windows 规格与启动
- `start_api.bat` 必须**纯 ASCII + CRLF，禁止中文注释**（cmd 按 GBK 解析）；可首行 `chcp 65001`；设 `PYTHONUTF8=1`、`PYTHONIOENCODING=utf-8`、`cd /d "%~dp0"`，直接调 `.venv\Scripts\python.exe api_server.py`，末尾 `pause`（出错时能看到信息）。**改完必须实跑验证一次**。
- `HOST` 默认 `0.0.0.0`（仅本机才改 `127.0.0.1`），默认端口 **8092**（与客户端默认地址一致；如用户改端口，同步告知）。
- 局域网访问三件套：`HOST=0.0.0.0` + 防火墙入站规则（`netsh advfirewall firewall add rule name="IndexTTS_API_8092" dir=in action=allow protocol=TCP localport=8092 profile=private`，需管理员，高风险先确认）+ 同网段/路由器未开 AP 隔离/IP 未变。
  - **本机 curl 自己的局域网 IP 不走防火墙过滤，不能作为局域网可达的验证**；必须另一台设备实测（没有第二台设备就明确说明这条未验证）。
- 登录自启（可选，注册表 `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` 加值 `IndexTTS_API_Start` 指向 bat）；安装/卸载 bat 纯 ASCII+CRLF 含 pause；端口被占时新实例报错停在 pause。
- 显存共存：与其他 GPU 服务（如 ComfyUI）同开时注意总显存；**若超限 Windows WDDM 会把权重换页到共享内存**——服务不崩、nvidia-smi 占用骤降、下次请求 ~1.5s 自动换回，这是正常现象不是挂了。

### 5.6 必须避开的坑（实做验证）
- 不要跑 `uv sync` / `uv run`：会重新 lock，拉可选 flash-attn 源码元数据，下载源很慢。
- 不要删 uv 的 Python 目录（`.venv` 报废）；不要删 `.venv`。
- 不要装 xformers / flash-attn / triton：xformers 0.0.35 无 sm120 kernel；flash-attn Windows wheel 必须精确匹配 torch 2.8.0+cu128，sm120 风险高；`use_accel` / `use_torch_compile` / `use_cuda_kernel` / `deepspeed` 都不开（实测结论：num_beams 3 只快 0.15~0.3s 且改变输出，不建议；use_cuda_kernel 收益 <0.05s）。
- BigVGAN 的 CUDA kernel 在 Windows 原生没编译，`use_cuda_kernel=False` 走 torch 回退。
- 模型路径名要和 `config.yaml` 对上；w2v-bert-2.0 不要 `conformer_shaw.pt`；bigvgan 只有 HF 有（需代理）。
- 不要运行 `webui.py`（拉 gradio 额外依赖，本任务不需要）。
- librosa/soundfile 报错先查 ffmpeg 是否在 PATH，不要乱降级 torch。
- checkpoints 用 ASCII 短路径。
- **curl 测试中文**：Git Bash 内联中文会被转 GBK→服务端 400。一律写 UTF-8 JSON 文件再 `--data-binary @file`，**且必须带 `-H "Content-Type: application/json"`**——漏了这个头 FastAPI 会报 "Input should be a valid dictionary" 400，看起来像引擎错误其实是测试姿势问题。
- 音色解析：不要 `split('/')`、不要取 basename、不要 strip `.wav`（客户端发的就是完整相对路径）。
- 输出重采样：若需重采样，在 float32 阶段用 soxr 做，再 clip 后 `×32767` 转 int16；int16 引擎先转 float32 再重采样；不要先转 int16 再线性插值（丢精度）。
- 清洗不能吞半角括号；`[]{}` 换空格不是删除。
- 清洗会删 `<>|`：若引擎支持 `<字|拼音>` 注音则 API 层不可用，需清洗前保护或加参数（IndexTTS 本任务不含此需求）。
- agent 环境跑命令（若由 AI 执行）：后台 Bash 不继承前台 cd，调 bat/脚本一律绝对路径；Git Bash 里 `reg`/`netsh` 的 `/v` `/d` 参数会被路径转换，加 `MSYS2_ARG_CONV_EXCL="*"` 或改用 `//v //d`；环境变量名带点时要 `env "VAR=..."` 前缀；`taskkill` 用 `//PID //F`。
- 引擎侧已知缺陷（全 0 情绪向量变 9 维、个别文本情绪识别抛异常）在 adapter 层 try/except 兜底，不向上抛、不 503。

### 5.7 测试与验收
- `py_compile` 全部通过。
- 临时起服（`start_api.bat` 实跑），等 `[api] model ready on cuda:0`。
- 用 UTF-8 JSON 文件测中文（规则见 5.6）：
  - `voices` / `models`：数量、多级路径、动态增删音色立即生效。
  - `speech`：**最小请求 `{"input","voice"}` 200**；带 `model` / `response_format` / `speed` / `lang` 等额外字段也 200（被忽略）；默认参数 200 `audio/wav`、`X-Lang`、`X-Cache: miss`；重复请求 hit；情绪越界/非数字/bool→400、emotion=0 与 1.0 正常合成且改参后 miss（缓存隔离）；空/超长 input→400；路径穿越/绝对路径→400；不存在 voice→404；`POST /v1/audio/voices`→405；未知路由→404；CORS OPTIONS 带 `access-control-allow-origin: *`；`API_KEY` 非空时无 token→401（默认 `API_KEY=""` 时此项跳过，或临时设 key 重启再测）。
  - WAV 头核对（22050Hz/单声道/16bit/时长合理）；峰值幅度无削波；无 NaN。
  - 响应头无非 ASCII 字节。
  - 局域网设备实测 200（不是本机 curl；没有第二台设备就注明未验证）。
- 测完停服，确认 8092 空闲；让用户自己双击 `start_api.bat` 启动。
- 输出：改动文件/函数清单、每个坑对应哪段代码、完整测试矩阵与结果、实测耗时与显存、启动方式（bat 路径、端口、局域网访问步骤）。

## 6. 最终输出要求
- 按顺序列出执行的命令和结果。
- 最终 `checkpoints/` 文件树和关键文件大小。
- 实际 torch/torchaudio/transformers 版本、CUDA 可用性、显存占用。
- 服务文件清单（`api_server.py` / `engine_adapter.py` / `start_api.bat` / `voices/`），`model ready` 日志与试听请求结果。
- 明确说明客户端该如何填：服务器地址（同机 `http://127.0.0.1:8092`；手机访问填 `http://<电脑局域网IP>:8092`）、API Key 留空、如何启动/停止服务。