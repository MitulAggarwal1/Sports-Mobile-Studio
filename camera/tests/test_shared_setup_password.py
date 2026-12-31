import secrets
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))
import provision


def test_per_camera_setup_password_is_read_from_protected_environment(monkeypatch):
    password = secrets.token_urlsafe(18)
    monkeypatch.setenv("GOLFCAM_SETUP_PASSWORD", password)

    assert provision.resolve_setup_password() == password


def test_invalid_per_camera_setup_password_is_rejected(monkeypatch):
    monkeypatch.setenv("GOLFCAM_SETUP_PASSWORD", "short")

    with pytest.raises(provision.ProvisioningError, match="8 to 63"):
        provision.resolve_setup_password()


def test_missing_per_camera_password_requires_configuration(monkeypatch):
    monkeypatch.delenv("GOLFCAM_SETUP_PASSWORD", raising=False)
    with pytest.raises(provision.ProvisioningError, match="8 to 63"):
        provision.resolve_setup_password()
