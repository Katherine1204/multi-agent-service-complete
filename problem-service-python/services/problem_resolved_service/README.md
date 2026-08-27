# Problem Resolved Service

This service evaluates whether a valid customer-service answer has actually solved the user's problem.

Layout:
```text
services/problem_resolved_service
|- app/
|  |- __init__.py
|  |- main.py
|- __init__.py
|- README.md
|- requirements.txt
```

Endpoints:
- `GET /health`
- `POST /resolve`

Request body:
```json
{
  "info": "full conversation text",
  "items": [],
  "validAnswers": [],
  "validAnswersJson": "[]",
  "data": [],
  "results": []
}
```

Response body:
```json
{
  "code": 0,
  "message": "ok",
  "data": [],
  "model": "mock-problem-resolver",
  "effectiveMode": "mock",
  "latencyMs": 10
}
```

Mock mode:
```powershell
C:\Users\63338\venvs\problem-python-service\Scripts\Activate.ps1
cd E:\hangdong_pros\problem-service\services\problem_resolved_service
pip install -r requirements.txt
$env:RESOLVER_MODE = "mock"
uvicorn app.main:app --host 127.0.0.1 --port 9004
```

HF mode:
```powershell
C:\Users\63338\venvs\problem-python-service\Scripts\Activate.ps1
cd E:\hangdong_pros\problem-service\services\problem_resolved_service
pip install -r requirements.txt
$env:RESOLVER_MODE = "hf"
$env:BASE_MODEL_DIR = "E:\models\Qwen3-8B"
$env:ADAPTER_DIR = "E:\hangdong_tool\model\resolution"
$env:RETURN_RAW = "true"
uvicorn app.main:app --host 127.0.0.1 --port 9004
```

Java side configuration:
```yaml
problem:
  resolve:
    mode: custom
    primary: custom
    fallback-to-llm: true
    custom:
      url: http://127.0.0.1:9004/resolve
      connect-timeout-ms: 2000
      read-timeout-ms: 120000
```
