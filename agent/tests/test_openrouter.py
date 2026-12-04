import json
import unittest

import httpx2
from pydantic import ValidationError

from agent.config import Settings
from agent.models import CandidateSummary
from agent.openrouter import OpenRouterProvider, ProviderError

MODEL = "baidu/ernie-5.5-flash-preview:free"
CANDIDATE = CandidateSummary(ref="candidate_1", kind="MAINTENANCE", event_count=2, max_severity="LOW")


class OpenRouterTests(unittest.TestCase):
    def setUp(self):
        self.settings = Settings(llm_provider="openrouter", llm_api_key="test-key")
        self.requests = []
        self.catalog = {"data": [{
            "id": MODEL, "pricing": {"prompt": "0", "completion": "0"},
            "supported_parameters": ["structured_outputs", "response_format"],
        }]}
        self.answer = {"model": MODEL, "choices": [{
            "finish_reason": "stop",
            "message": {"content": '{"proposals":[{"ref":"candidate_1","severity":"LOW"}]}'},
        }]}
        self.status = 200
        self.timeout = False
        self.raw = None

    def request(self, request):
        self.requests.append(request)
        if request.method == "GET":
            return httpx2.Response(200, json=self.catalog)
        if self.timeout:
            raise httpx2.ReadTimeout("sensitive text", request=request)
        if self.raw is not None:
            return httpx2.Response(self.status, content=self.raw)
        return httpx2.Response(self.status, json=self.answer)

    def provider(self):
        client = httpx2.Client(transport=httpx2.MockTransport(self.request))
        self.addCleanup(client.close)
        return OpenRouterProvider(self.settings, client)

    def test_strict_request_routing_auth_and_privacy(self):
        result = self.provider().decide((CANDIDATE,), 1)
        self.assertEqual(result["proposals"], [{"ref": "candidate_1", "severity": "LOW"}])
        catalog, completion = self.requests
        self.assertNotIn("Authorization", catalog.headers)
        self.assertEqual(completion.headers["Authorization"], "Bearer test-key")
        payload = json.loads(completion.content)
        self.assertEqual(payload["model"], MODEL)
        self.assertEqual(payload["max_tokens"], 4096)
        self.assertNotIn("models", payload)
        self.assertNotIn("tools", payload)
        self.assertEqual(payload["provider"], {"allow_fallbacks": False, "require_parameters": True,
                                               "max_price": {"prompt": 0, "completion": 0, "request": 0}})
        self.assertTrue(payload["response_format"]["json_schema"]["strict"])
        user = json.loads(payload["messages"][1]["content"])
        self.assertEqual(user["candidates"], [CANDIDATE.model_dump()])

    def test_rejects_bad_config(self):
        for env in ({}, {"LLM_API_KEY": "test-key", "LLM_MODEL": "paid-model"},
                    {"LLM_API_KEY": "test-key", "LLM_BASE_URL": "https://not-openrouter.invalid"}):
            with self.subTest(env=env), self.assertRaises(ValidationError):
                Settings.from_env({"LLM_PROVIDER": "openrouter", **env})

    def test_paid_missing_or_unsupported_catalog_entry(self):
        entry = self.catalog["data"][0]
        for patch, code in [
            ({"pricing": {"prompt": "0", "completion": "0", "request": "0.001"}}, "OPENROUTER_MODEL_NOT_FREE"),
            ({"id": "different:free"}, "OPENROUTER_MODEL_NOT_AVAILABLE"),
            ({"supported_parameters": ["response_format"]}, "OPENROUTER_STRUCTURED_OUTPUT_UNSUPPORTED"),
        ]:
            with self.subTest(code=code):
                self.catalog["data"] = [entry | patch]
                with self.assertRaisesRegex(ProviderError, f"^{code}$"):
                    self.provider().decide((CANDIDATE,), 1)
        self.assertTrue(all(request.method == "GET" for request in self.requests))

    def test_failures_sanitized_and_never_retried(self):
        for status, code in [(401, "AUTHENTICATION"), (403, "FORBIDDEN"), (429, "RATE_LIMIT"),
                             (500, "UNAVAILABLE"), (302, "REJECTED")]:
            with self.subTest(status=status):
                self.status = status
                self.requests.clear()
                with self.assertRaisesRegex(ProviderError, f"^OPENROUTER_{code}$"):
                    self.provider().decide((CANDIDATE,), 1)
                self.assertEqual([r.method for r in self.requests], ["GET", "POST"])
        self.timeout = True
        with self.assertRaisesRegex(ProviderError, "^OPENROUTER_TIMEOUT$"):
            self.provider().decide((CANDIDATE,), 1)

    def test_invalid_confirmation_and_oversized_response(self):
        self.answer["choices"][0]["message"]["content"] = "{bad"
        with self.assertRaisesRegex(ProviderError, "^OPENROUTER_INVALID_RESPONSE$"):
            self.provider().decide((CANDIDATE,), 1)
        self.raw = b"x" * (64 * 1024 + 1)
        with self.assertRaisesRegex(ProviderError, "^OPENROUTER_RESPONSE_TOO_LARGE$"):
            self.provider().decide((CANDIDATE,), 1)

    def test_budget_configured_at_three_including_failures(self):
        provider = self.provider()
        self.status = 429
        for _ in range(3):
            with self.assertRaisesRegex(ProviderError, "^OPENROUTER_RATE_LIMIT$"):
                provider.decide((CANDIDATE,), 1)
        with self.assertRaisesRegex(ProviderError, "^provider_call_limit_exceeded$"):
            provider.decide((CANDIDATE,), 1)
        self.assertEqual([r.method for r in self.requests], ["GET", "POST", "POST", "POST"])
