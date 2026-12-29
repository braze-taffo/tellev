# 提示词：VoxCPM2 本地部署 + OpenAI 兼容 TTS 服务（Windows）

你是 Windows 原生部署工程师。目标：在这台 Windows 电脑上从零部署 **VoxCPM2**（OpenBMB），并搭好 OpenAI 兼容的本地 TTS HTTP 服务（默认端口 **8093**），做到服务能启动、能合成中文 wav、客户端能通过 `GET /v1/audio/voices` 和 `POST /v1/audio/speech` 正常使用。

执行方式：**不要进入计划模式，直接动手**；只有高风险操作（防火墙规则、注册表、删除文件）先向用户确认；不要擅自 git commit。

### 地址
- 代码仓库：https://github.com/OpenBMB/VoxCPM（包名 `voxcpm`，`pip install -e .` 安装）
- 权重：HuggingFace `openbmb/VoxCPM2`；**ModelScope 国内备选 `OpenBMB/VoxCPM2`（直连快，优先）**

## 阶段一：环境与安装
环境与硬件约束：
1. Windows 原生 + NVIDIA 显卡（16GB 显存为参考，先 `nvidia-smi` 记录实际值；不用 WSL2/Docker）。若本机已跑其他语音/绘图服务（如 IndexTTS 8092），完全隔离，**端口用 8093**，不动其他服务的防火墙/端口。
2. `uv` 建独立 `.venv`，Python 3.10~3.12（用 3.11）；PyTorch >= 2.5；**sm120（RTX 50 系）必须 cu128+ 构建（用 cu130）**。若本机没有 `uv`，先帮用户安装 uv 并记录路径。
3. 默认项目目录：`%USERPROFILE%\voice\voxcpm`（用户另有指定就用用户指定）。目录保持 ASCII 短路径。下文写 `<VOX_DIR>`，执行时替换成实际绝对路径。
4. 运行时不联网：权重全落盘 + `local_files_only=True` + bat 里 `HF_HUB_OFFLINE=1`。
5. 防火墙规则属高风险操作，先向用户确认（给命令让用户管理员执行）。

安装步骤：
1. 检查 `nvidia-smi`（驱动需支持 CUDA 13）、`uv --version`。
2. `git clone --depth 1 https://github.com/OpenBMB/VoxCPM.git <VOX_DIR>`（GitHub 直连慢时走用户本机代理，先询问代理地址）；**期望 commit `300e4260b`**（hash 变了记录并重验 `build_prompt_cache` / `generate_with_prompt_cache` 签名）；目录已存在时不要删了重 clone（重装直接用现有目录）。
3. `cd <VOX_DIR> && uv venv --python 3.11 .venv`；**先装 torch**（避免 `-e .` 重装 CPU 版）：
   `uv pip install --python .venv/Scripts/python.exe torch torchaudio torchcodec --index-url https://download.pytorch.org/whl/cu130`（约 2~3GB，直连慢时走代理）
4. 再装包：`uv pip install --python .venv/Scripts/python.exe -e .`（torch 已满足不会重装）。
5. 装 triton（torch.compile 用）：`uv pip install --python .venv/Scripts/python.exe triton-windows`（3.9.0.post30 已验证）。
6. 装服务层：`uv pip install --python .venv/Scripts/python.exe fastapi uvicorn`（若 gradio 依赖已带则跳过）。`soxr` 由 librosa 传递安装（服务层降采样用；裁剪依赖时须手动装，否则首个合成请求 500）。
7. 验证：`import torch; torch.cuda.is_available()`（True、能力按实际）、`import voxcpm`、`import triton`。
   **禁止** `uv sync` / `uv run`（重新 lock 拉慢源）；保持 `pyproject.toml` / `uv.lock` 原样。所有 Python 命令用 `<VOX_DIR>\.venv\Scripts\python.exe`。

## 阶段二：权重下载（约 4.96GB，ModelScope 直连）
下载到 `<VOX_DIR>\checkpoints\VoxCPM2\`，来源 `https://modelscope.cn/models/OpenBMB/VoxCPM2/resolve/master/<file>`：
- `model.safetensors`（4580MB，字节数必须与 HF 页面一致）
- `audiovae.pth`（377MB）
- `config.json`（核对 `architecture: voxcpm2`、`out_sample_rate: 48000`、`dtype: bfloat16`）
- `tokenizer.json`、`tokenizer_config.json`、`special_tokens_map.json`、`tokenization_voxcpm2.py`

## 阶段三：基础推理测试（先不写 API）
用官方 Python API 跑 3 条并存 `.wav`：
```python
from voxcpm import VoxCPM
model = VoxCPM.from_pretrained(hf_model_id=r"<VOX_DIR>\checkpoints\VoxCPM2",
                               load_denoiser=False, local_files_only=True, device=None)  # device=None 不是 "cuda:0"！
sr = model.tts_model.sample_rate  # 应为 48000
wav = model.generate(text="(A young woman, gentle and sweet voice)怎么，这就受不了了？",
                     cfg_value=2.0, inference_timesteps=10, seed=42)
# 克隆: model.generate(text="(轻快带点期待)...", reference_wav_path="examples/reference_speaker.wav")
# 方言: model.generate(text="(四川话，带点戏谑和松弛感)...", seed=42)
```
记录：显存（allocated ~5.3GB / peak ~5.9GB）、单句耗时（design ~2s / 克隆首句含预热）、确认 48kHz。**与 ComfyUI 等其他 GPU 服务并存时**：先看显存余量再加载；超限会触发 WDDM 换页（服务不崩但计时失真）。

## 阶段四：OpenAI 兼容 FastAPI 服务

### 4.1 文件结构
- `api_server.py`：配置、FastAPI、路由、基础校验/清洗、音色扫描与路径解析、缓存、错误处理。顶部 docstring 即接口契约，改契约必须同步它。
- `engine_adapter.py`：`load_engine` / `synthesize` / `clear_voice_cache`（可选 `detect_emotion`）。所有参数带安全默认值与 None 兜底；单独脚本也能 import 使用。
- `start_api.bat`：启动脚本（规格见 4.5）。
- 可选 `api-auto-start.bat` / `api-auto-start-clear.bat`：登录自启/卸载（注册表 HKCU Run 方案）。
- `voices/`：放 `.wav` 参考音色（支持多级子目录）；可放示例音色用于测试，并提示用户自行添加。

### 4.2 HTTP 契约（必须完全一致）

`GET /v1/audio/voices`
- 递归扫描 `voices/` 下所有 `.wav`（支持多级子目录），返回 `{"voices": [...]}`，元素为相对 POSIX 路径。
- 跳过 `.` 开头文件/目录、符号链接；后缀不区分大小写；按路径排序；运行中增删改立即生效。

`GET /v1/models`
- 返回 `{"object":"list","data":[{"id":"<MODEL_ID>","object":"model","voices":[...]}],"voices":[...]}`；`MODEL_ID` 从配置读取（如 `voxcpm2`）。
- `data[].voices` 与顶层 `voices` 同一份数据，兼容按 OpenAI 形状拉取的客户端。

`POST /v1/audio/speech`
- 200 返回 `audio/wav` 字节流（**不是 JSON/base64**）。
- 响应头：`X-Lang`、`X-Cache: hit|miss`、`Content-Disposition: inline; filename="speech.wav"`。
- 输出采样率：默认统一 22050Hz 单声道 16bit PCM；`KEEP_NATIVE_SR=True` 时保留引擎原生采样率（VoxCPM2 原生 48000，默认 `KEEP_NATIVE_SR=False`，soxr 重采样）。
- 请求 JSON：
  - `input`（必填 string）：只做空值/超长（默认 2000）校验与基础清洗（换行→空格、去 emoji 与装饰符、空白合并；`*#~<>|_` 删除，`[]{}` 换成空格；**绝不删/改半角括号 `(` `)`**——那是多段拆段的依据，也不要把半角归一成全角）；清洗后空→400；超长→400。
  - `voice`（必填 string）：`voices/` 内相对路径，允许子目录；可省略 `.wav`；大小写不敏感；`\` 自动转 `/`；严格防路径穿越（只接受相对路径，拒绝绝对路径/盘符/`..`；空段/`.` 段直接忽略归一而非 400；解析后 `resolve()` 必须仍在 `voices/` 内）；不存在→404，message 带可用列表。
  - `emotion`（可选 0~1；缺省/null → 0.6；bool/非数字/越界→400）：引擎不支持则**校验后直接忽略**，不因传/不传报错。
  - 生成参数透传：`cfg_value`（number 0~5，默认 2.0）与 `inference_timesteps`（integer 1~100，默认 10）作为请求级参数：可选 + 服务端默认 + 校验（bool/类型错/越界→400）+ **参与结果缓存 key**；服务端日志在非默认值时打印。
  - `model` / `response_format` / `speed` / `lang` 等字段接受并忽略；未知字段一律忽略（不报 422）。
  - **客户端砍参数的最小请求兜底**：客户端可能只发 `{input, voice}`，或带 `model` / `response_format` / `speed` / `Authorization: Bearer local` 等字段。所有可选字段缺省或 null 都必须直接 200，由服务端给默认值：emotion→0.6、cfg→2.0、steps→10、lang→自动检测、`API_KEY` 为空时 Bearer 不校验。缺省字段绝不可导致 400/422。
- 语言自动检测（无 `lang` 参数）：阿拉伯字符→`ar`、假名→`ja`、汉字→`zh`、`ñ/¿/¡`/西语重音→`es`、否则 `en`。
- 错误体统一 OpenAI 风格：
  `{"error":{"message":...,"type":"invalid_request_error|server_error","param":null,"code":<status>},"detail":<同 message>}`
  覆盖 400/401/404/405/500/503；`RequestValidationError`→400；`StarletteHTTPException` 处理器覆盖路由级 404/405。
- 可选 Bearer 鉴权：`API_KEY` 为空=不校验；非空则要求 `Authorization: Bearer <key>`，失败 401 + `WWW-Authenticate: Bearer`。默认 `API_KEY=""`。
- CORS 全开：`allow_origins=["*"]`、`allow_methods=["*"]`、`allow_headers=["*"]`、`allow_credentials=False`（不要 `True` + `"*"`，浏览器会拒绝）。
- 没有音色上传接口：`POST /v1/audio/voices` → 405。
- 模型未就绪 → 503。
- **响应头禁止非 ASCII**：中文音色名不放响应头，不加 `X-Voice-Id`，`Content-Disposition` 文件名用 ASCII。

### 4.3 Adapter 接口与 VoxCPM2 决策
- `load_engine()`：加载模型，就绪后打印 `[api] model ready on cuda:0 (output sample rate: 48000)`。
- `synthesize(text, voice_path, emotion, lang, prompt_text=None, cfg_value=2.0, inference_timesteps=10) -> (sr, np.ndarray)`：返回引擎**原始采样率**（48000）与 float32 波形 [-1,1]。
- **服务层 `_pcm_to_wav_bytes` 必须按 dtype 归一**：float32 →（重采样）→ clip[-1,1] → `×32767` 转 int16；int16 直通（要重采样先转 float32）。**禁止对 float32 直接 `astype(np.int16)`**——会把 [-1,1] 截成全 0/±1，输出几乎静音。
- `clear_voice_cache()`：清 prompt_cache LRU + `torch.cuda.empty_cache()`。

VoxCPM2 的引擎决策（已定，按此实现）：
1. **前导/多段 `(...)` 是官方风格指令：keep，不剥离**；且引擎只有第一段生效 → **adapter 必须自己拆多段**：
   - `split_paren_segments(text)` 公开导出，按 `\(([^()]*)\)` 切 `(instruct, text)` 列表。
   - 规则：残留前缀成无指令段（`instruct=None`）；括号内容只作用于紧随其后的正文；空正文段跳过；整句只有括号回退原文单次推理；全角 `（）` 与未闭合 `(` 不拆；**连续括号只留最后一个（前者丢弃）、尾部无正文括号丢弃、嵌套半角括号不支持**（`(a(b)c)` 会按内层切成残缺正文，客户端勿生成，实现可打日志）。
   - 逐段独立推理：有 instruct 用 `f"({instruct}){body}"` 重新包括号、无 instruct 只发 body、同固定 seed。
   - **48kHz 原生采样率下拼接**：段间默认 250ms 全零静音（`SEGMENT_GAP_MS`，插在每个非首段之前，0=真无缝）+ 每段首尾默认 12ms **半余弦**淡入淡出（`SEGMENT_FADE_MS`，`0.5*(1-cos)`；段长 ≤ 2×淡入窗口 ≈ 24ms@48kHz 时跳过）；拼接参数是模块常量非请求参数、改动需重启（内存缓存随重启清空）；最后服务层统一 soxr 降采样/打包。
   - 加 `MAX_SEGMENTS`（如 32，超限 400），防 2000 字输入含几百个括号时串行跑几分钟。
   - 接口层职责：拆段在清洗之后；缓存 key 的 `seg_struct` 调 adapter 导出的同一个 `split_paren_segments(清洗后 text)` 派生（不要在 api_server 重写正则，防两层规则漂移）；日志多段打印 `segs=N`。
2. **emotion：不支持**。校验后忽略（仍参与缓存 key）。
3. **生成参数透传**：`cfg_value` 与 `inference_timesteps`，规则见 4.2；耗时与 timesteps 近似正比。
4. **终极克隆**：`voices/` 内与 `.wav` 同名的 `.txt`（UTF-8 转写）存在时，同一 wav 作 `prompt_wav_path` + `prompt_text` + `reference_wav_path`；`.txt` 的 mtime 进缓存 key。
5. **prompt_cache 复用（必做优化）**：官方 `build_prompt_cache()` / `generate_with_prompt_cache()` 建一次循环复用（引擎裸 `generate()` 每次都重新 librosa+VAE 编码，实测 42~140ms/次）。adapter 按 voice 维护 LRU（key=路径+mtime+size+转写 hash，MAX 8）；**输出与无缓存路径逐位一致**（应实测 max|diff|=0.0）。
6. **输出采样率**：原生 48000，`KEEP_NATIVE_SR=False`（默认统一 22050，soxr 在 float32 阶段重采样）。
7. **启动预热**：lifespan 对第一个音色跑一句超短合成（~2.5s），把首次克隆请求 ~19s 的一次性 kernel/prefill 开销挪到启动期。预热用 `prompt_text=None` 的 reference 路径（build_prompt_cache + generate_with_prompt_cache）；带 `.txt` 的音色首次终极克隆请求仍多付一次 prompt_cache 编码 ~0.1s（不是 19s）。
8. **多段拆分与拼接**：见本清单第 1 条及上述拆分规则。

`load_engine` 关键写法：
```python
_engine = VoxCPM.from_pretrained(hf_model_id=str(model_dir), load_denoiser=False,
                                 local_files_only=True, device=None)  # 千万别传 "cuda:0"
```

### 4.4 缓存与并发
- 结果缓存 key 必须包含：`(engine_id, voice 相对路径, voice mtime_ns, size, prompt_text mtime_ns, 清洗后 text, 拆分段结构 seg_struct, lang, emotion, cfg_value, inference_timesteps)`。
  - `engine_id` 用 `voxcpm2` 之类常量，换模型版本时整体失效；mtime/size 保证音色文件被替换后不返回旧音频。
  - `seg_struct` = tuple(adapter 同一个 `split_paren_segments(清洗后 text)` 的结果)，保证 api_server 缓存 key 与 adapter 实际推理切法同源。
  - 多段拼接常量（SEGMENT_GAP_MS / SEGMENT_FADE_MS）不进 key：内存缓存随重启清空，改常量=重启。
- LRU 32（内存够可 64）；命中 ~几 ms，`X-Cache: hit`。
- voice 文件被原地替换（mtime/size 变）时触发 `clear_voice_cache()`。
- GPU 推理用 `threading.Lock` 串行（api_server 外层锁 + adapter 内层锁两层互不冲突）；多段合成整段循环持锁。

### 4.5 Windows 规格与启动
- `start_api.bat` 必须**纯 ASCII + CRLF，禁止中文注释**（cmd 按 GBK 解析）；可首行 `chcp 65001`；设 `PYTHONUTF8=1`、`PYTHONIOENCODING=utf-8`、`HF_HUB_OFFLINE=1`，`cd /d "%~dp0"`，末尾 `pause`。**改完必须实跑验证一次**。

`start_api.bat` 内容要点：
```
@echo off
chcp 65001 >nul
cd /d "%~dp0"
set PYTHONUTF8=1
set PYTHONIOENCODING=utf-8
set HF_HUB_OFFLINE=1
set TRITON_PTXAS.EXE_PATH=<本机 CUDA 13 ptxas.exe 的完整路径，见下>
set TRITON_DEFAULT_FP_FUSION=1
".venv\Scripts\python.exe" api_server.py
pause
```
- `TRITON_PTXAS.EXE_PATH`：triton JIT 会用系统 PATH 里的 ptxas，若是老版本（如 CUDA 12.x）会报 `Unknown option '-regAllocOptLevel'`。若本机有 CUDA 13 的 ptxas（例如安装了 CUDA 13 Toolkit，常见路径 `C:\Program Files\NVIDIA GPU Computing Toolkit\CUDA\v13.x\bin\ptxas.exe`，或已有的 CUDA 13 整合包），把变量指向它。**找不到就不设这一行**：triton 编译失败时引擎 try/except 自动回退 eager（能跑，日志出现 `torch.compile disabled`，慢约 1.5×），不要为此卡住安装。变量名带点，bash 里传递要用 `env "TRITON_PTXAS.EXE_PATH=..."`。
- `TRITON_DEFAULT_FP_FUSION=1` 锁定 triton 3.9 的 FP 融合默认，防升级后数值漂移。
- `HOST` 默认 `0.0.0.0`（仅本机才改 `127.0.0.1`），默认端口 **8093**（与客户端默认地址一致）。
- 局域网访问三件套：`HOST=0.0.0.0` + 防火墙入站规则（`netsh advfirewall firewall add rule name="VoxCPM_API_8093" dir=in action=allow protocol=TCP localport=8093 profile=private`，需管理员，高风险先确认）+ 同网段/路由器未开 AP 隔离/IP 未变。
  - **本机 curl 自己的局域网 IP 不走防火墙过滤，不能作为局域网可达的验证**；必须另一台设备实测（没有第二台设备就明确说明未验证）。
- 登录自启（可选，注册表 `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` 加值 `VoxCPM_API_Start` 指向 bat）；安装/卸载 bat 纯 ASCII+CRLF 含 pause；端口被占时新实例报错停在 pause。
- 显存共存：与其他 GPU 服务同开时注意总显存；**若超限 Windows WDDM 会把权重换页到共享内存**——服务不崩、nvidia-smi 占用骤降、下次请求 ~1.5s 自动换回，这是正常现象不是挂了。

### 4.6 torch.compile 三道门（都验证过）
1. `device=None`——引擎 `optimize()` 检查 `self.device != "cuda"`（精确字符串），传 `"cuda:0"` 会静默禁用编译（auto 解析恰好返回 `"cuda"`）。
2. triton 必须装 + （可选）`TRITON_PTXAS.EXE_PATH` 指向 CUDA 13 的 ptxas（否则 JIT 抓到系统老 ptxas 报错，回退 eager）。
3. 编译失败引擎 try/except 自动回退 eager，不会崩；日志出现 `torch.compile disabled` 就是没生效。
代价：启动多 ~76s 编译预热（`model ready` 前共 ~2 分钟）；每个新参考长度的音色首次请求 +2~3s；收益：LM 循环 10→15 it/s（1.5×），3 段请求 5.5s→3.7s。

### 4.7 必须避开的坑（实做验证）
- 权重下载 ModelScope 直连快；HF 一切走代理；运行时离线（`local_files_only=True` + `HF_HUB_OFFLINE=1`）。
- `device="cuda:0"` 禁用 compile（精确字符串比较）；必须 `device=None`。
- triton 抓系统老 ptxas → 设置 `TRITON_PTXAS.EXE_PATH`；设不了就接受回退 eager。
- 多段只有第一段生效是引擎行为 → adapter 拆分逐段推理。
- 多段边界：连续括号只留最后一个、尾部括号丢弃、嵌套半角括号会切残（客户端勿生成）；`MAX_SEGMENTS` 上限防串行爆炸；清洗不能吞半角括号。
- 引擎裸 `generate()` 每次重编码参考音频 → prompt_cache LRU。
- 48k→22k 用 soxr 在 float32 阶段做，int16 后再插值会丢精度；`_pcm_to_wav_bytes` 禁止对 float32 直接 `astype(np.int16)`。
- **curl 测试中文**：Git Bash 内联中文会被转 GBK→服务端 400。一律写 UTF-8 JSON 文件再 `--data-binary @file`，**且必须带 `-H "Content-Type: application/json"`**——漏了这个头 FastAPI 会报 "Input should be a valid dictionary" 400，看起来像引擎错误其实是测试姿势问题。
- 音色解析：不要 `split('/')`、不要取 basename、不要 strip `.wav`（客户端发的就是完整相对路径）。
- 与 ComfyUI 并存：两份模型超显存会触发 WDDM 换页（nvidia-smi 骤降但服务没挂，下个请求 ~1.5s 换回）。
- agent 环境坑：后台 Bash 不继承 cd（一律绝对路径）；Git Bash 下 `reg`/`netsh` 参数 `/v` 会被路径转换（`MSYS2_ARG_CONV_EXCL="*"` 或 `//v`）；`taskkill //PID //F`；环境变量名带点用 `env "VAR=..."`。
- 不要擅自 git commit；改契约同步 docstring + CLAUDE.md。
- `soxr` 由 librosa 传递安装；裁剪依赖时须手动装，否则首个合成请求 500。

## 阶段五：测试与验收
- `py_compile` 全部通过；`start_api.bat` 实跑等 `[api] model ready on cuda:0 (output sample rate: 48000)`。
- **最小请求**（客户端砍参数场景）`{"input","voice"}` 与带 `model`/`response_format`/`speed` 的请求 → 200（被忽略字段不报错）。
- 3 段括号验收用例：`(轻快带笑，语速偏快)今天这事儿可太有意思啦，你绝对猜不到！(压低声音，卖关子)……算了，先不告诉你。(音量微升，尾音上挑)急了吧？` → 200 `audio/wav`、~9.3s 音频、`segs=3`、无削波无 NaN；时长 ≈ Σ段时长 + (3-1)×250ms；段边界采样≈0（gap 全零 + fade 生效）；同文本二次请求 `X-Cache: hit`；`(A)x(B)y` 与 `(A)xy` 均 miss 且字节不同；单段 `"(A)x"` 不加 fade/gap。
- **拆分边界单测**（直接 import `split_paren_segments`）：`"(A)x(B)y"`→2 段；`"pre(A)x"`→无指令段+指令段；`"(A)(B)x"`→只留 `(B,x)`；`"pre(A)"`→尾部括号丢弃；`"(A)"`→`[]`（回退原文单次推理、请求 200）；`"你好（笑）世界"` 不拆；`"(未闭合"` 不拆；`"(a(b)c)"` 按内层切成 `[('','(a'),('b','c)')]`（当前行为，客户端勿生成嵌套）。
- 通用契约全套测试（UTF-8 JSON 文件测中文）：`voices`/`models` 数量、多级路径、动态增删；`speech` 默认 200 `audio/wav`/`X-Lang`/`X-Cache: miss`，重复 hit，`cfg_value` / `inference_timesteps` 非默认值正常合成、同参数 hit、改参数 miss；bool/越界/空/超长→400；路径穿越→400；不存在 voice→404；`POST /v1/audio/voices`→405；未知路由→404；CORS OPTIONS 带 `access-control-allow-origin: *`；`API_KEY` 非空时无 token→401（默认 `API_KEY=""` 时跳过，或临时设 key 重启测）；WAV 头（采样率/声道/位深/时长）合理、峰值无削波、无 NaN；响应头无 ASCII 外字节；局域网另一台设备实测 200（不是本机 curl）。
- 测完停服确认 8093 空闲，让用户自己双击 `start_api.bat`。
- 防火墙（需用户管理员执行，先确认）：`netsh advfirewall firewall add rule name="VoxCPM_API_8093" dir=in action=allow protocol=TCP localport=8093 profile=private`。
- 自启（可选，需确认）：注册表 HKCU Run 值 `VoxCPM_API_Start` = `"<VOX_DIR>\start_api.bat"`。

## 最终输出要求
- 改动文件/函数清单、每个坑对应哪段代码、完整测试矩阵与结果、实测耗时与显存。
- 服务文件清单（`api_server.py` / `engine_adapter.py` / `start_api.bat` / `voices/`）、`model ready` 日志与试听结果。
- 明确说明客户端该如何填：服务器地址（同机 `http://127.0.0.1:8093`；手机访问填 `http://<电脑局域网IP>:8093`）、API Key 留空、如何启动/停止服务。