import os
from collections.abc import Mapping
from datetime import time
from pathlib import Path
from typing import Literal
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from pydantic import AnyHttpUrl, BaseModel, ConfigDict, Field, SecretStr, field_validator, model_validator

OPENROUTER_URL = "https://openrouter.ai/api/v1"


class Settings(BaseModel):
    model_config = ConfigDict(frozen=True, hide_input_in_errors=True, validate_default=True)

    mcp_url: AnyHttpUrl = "http://127.0.0.1:8083/mcp"
    llm_provider: Literal["mock", "openrouter"] = "mock"
    llm_base_url: Literal["https://openrouter.ai/api/v1"] = OPENROUTER_URL
    llm_model: str = "baidu/ernie-5.5-flash-preview:free"
    llm_api_key: SecretStr | None = Field(default=None, exclude=True, repr=False)
    buildings: tuple[str, ...] = ("A", "B")
    timezone: str = "Europe/Bucharest"
    run_time: time = time(8)
    fault_threshold: int = Field(default=2, ge=2)
    noshow_threshold: int = Field(default=2, ge=2)
    max_proposals: int = Field(default=5, ge=1, le=5)
    max_llm_calls: int = Field(default=3, ge=1, le=3)
    journal_path: Path = Path(__file__).resolve().parents[1] / ".agent-state" / "writes.sqlite3"

    @model_validator(mode="after")
    def check_openrouter(self) -> "Settings":
        if self.llm_provider == "openrouter":
            if not self.llm_model.endswith(":free"):
                raise ValueError("OpenRouter requires an explicit :free model")
            if self.llm_api_key is None or not self.llm_api_key.get_secret_value().strip():
                raise ValueError("OpenRouter requires LLM_API_KEY")
        return self

    @field_validator("mcp_url")
    @classmethod
    def reject_credentials(cls, url: AnyHttpUrl) -> AnyHttpUrl:
        if url.username is not None or url.password is not None or url.query or url.fragment:
            raise ValueError("MCP_URL must not contain credentials, query parameters, or a fragment")
        return url

    @field_validator("llm_model")
    @classmethod
    def check_model(cls, name: str) -> str:
        if not name.strip():
            raise ValueError("LLM_MODEL must not be blank")
        return name.strip()

    @field_validator("buildings", mode="before")
    @classmethod
    def parse_buildings(cls, value: str | tuple[str, ...]) -> tuple[str, ...]:
        values = value.split(",") if isinstance(value, str) else value
        buildings = tuple(building.strip() for building in values)
        if not buildings or not all(buildings) or len({b.lower() for b in buildings}) != len(buildings):
            raise ValueError("AGENT_BUILDINGS requires distinct, non-blank building names")
        return buildings

    @field_validator("timezone")
    @classmethod
    def check_timezone(cls, name: str) -> str:
        try:
            ZoneInfo(name)
        except (ValueError, ZoneInfoNotFoundError):
            raise ValueError("AGENT_TIMEZONE must name an IANA timezone") from None
        return name

    @field_validator("run_time")
    @classmethod
    def check_run_time(cls, value: time) -> time:
        if value.tzinfo is not None or value.second or value.microsecond:
            raise ValueError("AGENT_RUN_TIME must be a local time with minute precision")
        return value

    @classmethod
    def from_env(cls, env: Mapping[str, str] | None = None) -> "Settings":
        source = os.environ if env is None else env
        variables = {
            "mcp_url": "MCP_URL",
            "llm_provider": "LLM_PROVIDER",
            "llm_base_url": "LLM_BASE_URL",
            "llm_model": "LLM_MODEL",
            "llm_api_key": "LLM_API_KEY",
            "buildings": "AGENT_BUILDINGS",
            "timezone": "AGENT_TIMEZONE",
            "run_time": "AGENT_RUN_TIME",
            "fault_threshold": "AGENT_FAULT_THRESHOLD",
            "noshow_threshold": "AGENT_NOSHOW_THRESHOLD",
            "max_proposals": "AGENT_MAX_PROPOSALS",
            "max_llm_calls": "AGENT_MAX_LLM_CALLS",
            "journal_path": "AGENT_JOURNAL_PATH",
        }
        return cls.model_validate({field: source[key] for field, key in variables.items() if key in source})
