import secrets
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))
import provision


def test_shared_setup_password_is_read_from_protected_environment(monkeypatch):
    generated_passphrase = secrets.token_urlsafe(18)
    monkeypatch.setenv("GOLFCAM_SETUP_PASSWORD", generated_passphrase)

    assert provision.resolve_setup_password() == generated_passphrase


def test_invalid_shared_setup_password_is_rejected(monkeypatch):
    monkeypatch.setenv("GOLFCAM_SETUP_PASSWORD", "short")

    with pytest.raises(provision.ProvisioningError, match="8 to 63"):
        provision.resolve_setup_password()
