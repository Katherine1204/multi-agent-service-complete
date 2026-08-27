# Answer Validity Service

客服回答有效性判断子服务，供 Java 主服务通过 HTTP 调用。

当前目录结构下，这个子服务位于：

```text
E:\hangdong_pros\problem-service\services\answer_validity_service
```

## 目录结构

```text
answer_validity_service
├─ app
│  ├─ __init__.py
│  └─ main.py
├─ requirements.txt
├─ README.md
└─ __init__.py
```

说明：

- `app/main.py`：FastAPI 服务入口
- `requirements.txt`：当前子服务依赖
- `README.md`：启动与联调说明

## 接口

- `GET /health`
- `POST /validate`

请求体字段：

```json
{
  "info": "完整通话文本，可选",
  "rag": "[{\"针对的问题\":\"...\",\"问题大类编号\":\"...\"}]",
  "items": [
    {
      "针对的问题": "...",
      "问题大类编号": "...",
      "问题大类名称": "...",
      "问题小类编号": "...",
      "问题小类名称": "...",
      "客服回答": "...",
      "原文摘要": "...",
      "解释": "..."
    }
  ],
  "data": [
    {
      "针对的问题": "...",
      "问题大类编号": "...",
      "问题大类名称": "...",
      "问题小类编号": "...",
      "问题小类名称": "...",
      "客服回答": "...",
      "原文摘要": "...",
      "解释": "..."
    }
  ]
}
```

说明：

- `info`：可选，保留给联调日志
- `rag`：字符串形式的分类 / RAG 结果 JSON
- `items`：已解析后的分类结果数组
- `data`：兼容直接传入 `classify_service` 的整段 `data`
- 优先使用 `items`；为空时回退到 `rag`，再回退到 `data`

返回结构固定为：

```json
{
  "code": 0,
  "message": "ok",
  "data": [
    {
      "针对的问题": "是否会额外收费",
      "问题大类编号": "05",
      "问题大类名称": "询问是否需要额外收费",
      "问题小类编号": "003",
      "问题小类名称": "长期与期限费用类：询问长期使用、后续及特定期限后的费用",
      "客服回答": "不会额外收费，只是套餐说明。",
      "判断回答是否有效": "是",
      "判断原因": "客服回答与用户问题属于同一话题",
      "原文摘要": "客户：为什么后续还要收费？",
      "解释": "客户担心后续出现额外收费"
    }
  ],
  "model": "qwen3-8b-lora-answer-validity",
  "effectiveMode": "hf",
  "latencyMs": 800,
  "raw": "可选，仅在 RETURN_RAW=true 时返回"
}
```

## 运行前准备

### 1. 代码目录

当前子服务目录：

```text
E:\hangdong_pros\problem-service\services\answer_validity_service
```

### 2. 虚拟环境

推荐做法：

- 代码放在 `E:` 盘
- Python 虚拟环境放在 `C:` 盘
- `answer_validity_service`、`extract_service` 和 `classify_service` 共用同一个虚拟环境

创建虚拟环境：

```powershell
python -m venv C:\Users\63338\venvs\problem-python-service
```

激活虚拟环境：

```powershell
C:\Users\63338\venvs\problem-python-service\Scripts\Activate.ps1
```

进入子服务目录并安装依赖：

```powershell
cd E:\hangdong_pros\problem-service\services\answer_validity_service
pip install -r requirements.txt
```

如果这个虚拟环境还要同时运行提取服务和分类服务，再额外执行：

```powershell
cd E:\hangdong_pros\problem-service\services\extract_service
pip install -r requirements.txt

cd E:\hangdong_pros\problem-service\services\classify_service
pip install -r requirements.txt
```

### 3. GPU 依赖

如果要运行真实模型，必须安装 GPU 版 PyTorch。

当前已验证可用的一组环境：

- Python 3.10
- `torch 2.11.0+cu128`
- CUDA 12.8
- NVIDIA GeForce RTX 5090

验证命令：

```powershell
python -c "import torch; print(torch.__version__); print(torch.cuda.is_available()); print(torch.version.cuda); print(torch.cuda.get_device_name(0) if torch.cuda.is_available() else 'CPU')"
```

## 模型说明

当前有效性服务的真实模型由两部分组成：

1. base model：`Qwen3-8B`
2. LoRA adapter：`E:\hangdong_tool\model\validity\customer_service_validity_500_dataset`

注意：

- `E:\hangdong_tool\model\validity` 是模型根目录，服务会自动识别其中实际的 adapter 子目录
- 启动 `hf` 模式时，必须同时提供 `BASE_MODEL_DIR` 和 `ADAPTER_DIR`

base model 路径示例：

```text
E:\models\Qwen3-8B
```

## 运行模式

### 1. mock 模式

适合先和 Java 联调，不依赖真实模型。

```powershell
C:\Users\63338\venvs\problem-python-service\Scripts\Activate.ps1
cd E:\hangdong_pros\problem-service\services\answer_validity_service
pip install -r requirements.txt
$env:VALIDATOR_MODE = "mock"
uvicorn app.main:app --host 127.0.0.1 --port 9003
```

说明：

- `mock` 模式仍然会返回完整标准字段
- 空回答会直接标记为 `否`
- 非空回答会按轻量规则判断是否与问题同话题

### 2. hf 模式

适合加载 `Qwen3-8B + LoRA adapter` 的真实模型。

```powershell
C:\Users\63338\venvs\problem-python-service\Scripts\Activate.ps1
cd E:\hangdong_pros\problem-service\services\answer_validity_service
pip install -r requirements.txt
$env:VALIDATOR_MODE = "hf"
$env:BASE_MODEL_DIR = "E:\models\Qwen3-8B"
$env:ADAPTER_DIR = "E:\hangdong_tool\model\validity"
$env:RETURN_RAW = "true"
uvicorn app.main:app --host 127.0.0.1 --port 9003
```

说明：

- `VALIDATOR_MODE=mock`：使用轻量规则返回结果，适合验证 Java 联调链路
- `VALIDATOR_MODE=hf`：加载真实模型进行回答有效性判断
- `RETURN_RAW=true`：返回模型原始输出，便于调试 JSON 格式问题

## 健康检查

```powershell
Invoke-RestMethod http://127.0.0.1:9003/health
```

返回字段说明：

- `mode`：当前运行模式
- `effectiveMode`：真实生效模式，可能是 `hf`、`hf-cpu` 或 `mock-fallback`
- `loaded`：真实模型是否已加载
- `loadError`：模型加载失败时的错误信息
- `adapterDir`：最终实际使用的 adapter 目录

## 有效性测试

```powershell
$body = @{
  items = @(
    @{
      针对的问题 = "是否会额外收费"
      问题大类编号 = "05"
      问题大类名称 = "询问是否需要额外收费"
      问题小类编号 = "003"
      问题小类名称 = "长期与期限费用类"
      客服回答 = "不会额外收费，只是套餐说明。"
      原文摘要 = "客户：为什么后续还要收费？"
      解释 = "客户担心后续出现额外收费"
    }
  )
} | ConvertTo-Json -Depth 10

Invoke-RestMethod `
  -Uri http://127.0.0.1:9003/validate `
  -Method Post `
  -ContentType "application/json" `
  -Body $body
```

## Java 侧配置

如果后续要把 Java 侧改成 HTTP 调用，这个服务建议配置为：

```yaml
problem:
  answer-validity:
    mode: custom
    primary: custom
    custom:
      url: http://127.0.0.1:9003/validate
      connect-timeout-ms: 2000
      read-timeout-ms: 120000
```

## 当前建议的调试顺序

1. 先用 `mock` 模式跑通 Python -> Java 联调
2. 手工测试 `/health` 和 `/validate`
3. 再切换到 `hf` 模式验证真实模型加载
