"""The pins of this project follow the image: the dbt venv runs carga.py with its own versions."""

import re
import tomllib
from pathlib import Path

import pytest

import vortex_common

RAIZ = Path(__file__).resolve().parents[1]
PROJETO = tomllib.loads((RAIZ / "pyproject.toml").read_text(encoding="utf-8"))["project"]


@pytest.mark.parametrize("pacote", ["duckdb", "requests"])
def test_same_version_as_the_dbt_venv(pacote):
    lock = (RAIZ.parent / "dbt" / "requirements.txt").read_text(encoding="utf-8")
    versao = re.search(rf"^{pacote}==(\S+)", lock, re.MULTILINE).group(1)
    assert f"{pacote}=={versao}" in PROJETO["dependencies"]


def test_version_matches_the_package():
    assert vortex_common.__version__ == PROJETO["version"]
