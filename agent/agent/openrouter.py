import json
from decimal import Decimal, InvalidOperation

import httpx2

from .config import Settings
from .models import CandidateSummary, Decisions

REQUEST_LIMIT = 16 * 1024
RESPONSE_LIMIT = 64 * 1024
CATALOG_LIMIT = 4 * 1024 * 1024


class ProviderError(Exception):
    """Fixed diagnostic codes safe to include in a report."""


class OpenRouterProvider:
    def __init__(self, settings: Settings, client: httpx2.Client):
        if settings.llm_provider != "openrouter" or settings.llm_api_key is None:
            raise ValueError("OpenRouter configuration required")
        self._client = client
        self._base = settings.llm_base_url
        self._headers = {"Authorization": f"Bearer {settings.llm_api_key.get_secret_value()}"}
        self._model = settings.llm_model
        self._remaining = settings.max_llm_calls
        self._catalog_verified = False

    def _json(self, method: str, path: str, limit: int, body: bytes | None = None) -> object:
        headers = {"Accept": "application/json"}
        if body is not None:
            headers.update(self._headers)
            headers["Content-Type"] = "application/json"
        try:
            with self._client.stream(method, self._base + path, headers=headers, content=body,
                                     timeout=httpx2.Timeout(45, connect=5),
                                     follow_redirects=False) as response:
                status = response.status_code
                if status != 200:
                    code = {401: "OPENROUTER_AUTHENTICATION", 403: "OPENROUTER_FORBIDDEN",
                            429: "OPENROUTER_RATE_LIMIT"}.get(status)
                    raise ProviderError(code or ("OPENROUTER_UNAVAILABLE" if status >= 500
                                                 else "OPENROUTER_REJECTED"))
                data = bytearray()
                for chunk in response.iter_bytes(chunk_size=8192):
                    if len(data) + len(chunk) > limit:
                        raise ProviderError("OPENROUTER_RESPONSE_TOO_LARGE")
                    data.extend(chunk)
                return json.loads(data)
        except httpx2.TimeoutException:
            raise ProviderError("OPENROUTER_TIMEOUT") from None
        except httpx2.HTTPError:
            raise ProviderError("OPENROUTER_TRANSPORT_ERROR") from None
        except (ValueError, RecursionError):
            raise ProviderError("OPENROUTER_INVALID_RESPONSE") from None

    def _verify_catalog(self) -> None:
        catalog = self._json("GET", "/models", CATALOG_LIMIT)
        try:
            entry = next(item for item in catalog["data"] if item["id"] == self._model)
            prices = entry["pricing"]
            if not {"prompt", "completion"} <= prices.keys() or any(
                Decimal(str(price)) != 0 for price in prices.values()
            ):
                raise ProviderError("OPENROUTER_MODEL_NOT_FREE")
            if not {"structured_outputs", "response_format"} <= set(entry["supported_parameters"]):
                raise ProviderError("OPENROUTER_STRUCTURED_OUTPUT_UNSUPPORTED")
        except StopIteration:
            raise ProviderError("OPENROUTER_MODEL_NOT_AVAILABLE") from None
        except (TypeError, KeyError, AttributeError, InvalidOperation):
            raise ProviderError("OPENROUTER_INVALID_CATALOG") from None
        self._catalog_verified = True

    def decide(self, candidates: tuple[CandidateSummary, ...], limit: int) -> object:
        if self._remaining <= 0:
            raise ProviderError("provider_call_limit_exceeded")
        if not self._catalog_verified:
            self._verify_catalog()
        request = {
            "model": self._model,
            "provider": {
                "allow_fallbacks": False,
                "require_parameters": True,
                "max_price": {"prompt": 0, "completion": 0, "request": 0},
            },
            "max_tokens": 4096,
            "messages": [
                {"role": "system", "content": (
                    "Choose or omit eligible candidates. Return only the specified JSON. "
                    "Use supplied references once at most. Use null severity for penalties. "
                    "For maintenance choose LOW or MEDIUM, never above the candidate cap."
                )},
                {"role": "user", "content": json.dumps({
                    "limit": limit,
                    "candidates": [candidate.model_dump() for candidate in candidates],
                })},
            ],
            "response_format": {"type": "json_schema", "json_schema": {
                "name": "proposal_decisions", "strict": True,
                "schema": Decisions.model_json_schema(),
            }},
        }
        body = json.dumps(request).encode("utf-8")
        if len(body) > REQUEST_LIMIT:
            raise ProviderError("OPENROUTER_REQUEST_TOO_LARGE")
        self._remaining -= 1
        response = self._json("POST", "/chat/completions", RESPONSE_LIMIT, body)
        try:
            choices = response["choices"]
            if response["model"] != self._model or len(choices) != 1:
                raise ValueError
            choice = choices[0]
            message = choice["message"]
            if choice["finish_reason"] != "stop" or message.get("refusal"):
                raise ValueError
            return Decisions.model_validate_json(message["content"]).model_dump()
        except (TypeError, KeyError, IndexError, AttributeError, ValueError):
            raise ProviderError("OPENROUTER_INVALID_RESPONSE") from None
