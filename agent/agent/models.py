from typing import Annotated, Literal

from pydantic import AwareDatetime, BaseModel, BeforeValidator, ConfigDict, Field

TargetId = Annotated[int, Field(strict=True, gt=0, le=2**63 - 1)]
Kind = Literal["MAINTENANCE", "PENALTY"]
Severity = Literal["LOW", "MEDIUM"]


def require_timestamp_string(value: object) -> str:
    if not isinstance(value, str) or "T" not in value:
        raise ValueError("Expected an ISO timestamp string")
    return value


WireTimestamp = Annotated[AwareDatetime, BeforeValidator(require_timestamp_string)]


class Fault(BaseModel):
    model_config = ConfigDict(frozen=True)
    fault_id: TargetId = Field(alias="faultId")
    machine_id: TargetId = Field(alias="machineId")
    reported_at: WireTimestamp = Field(alias="reportedAt")


class NoShow(BaseModel):
    model_config = ConfigDict(frozen=True)
    booking_id: TargetId = Field(alias="bookingId")
    user_id: TargetId = Field(alias="userId")
    no_show_at: WireTimestamp = Field(alias="noShowAt")


class FaultsResult(BaseModel):
    faults: list[Fault] = Field(alias="deviceErrors")


class NoShowsResult(BaseModel):
    no_shows: list[NoShow] = Field(alias="noShows")


class CandidateSummary(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)
    ref: str
    kind: Kind
    event_count: int
    max_severity: Severity | None


class Decision(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, frozen=True)
    ref: str
    severity: Severity | None


class Decisions(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    proposals: list[Decision]
