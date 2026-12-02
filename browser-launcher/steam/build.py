#!/usr/bin/env python3
"""Canonical build entry used by browser-launcher/scripts/build.py."""
import pathlib, runpy
runpy.run_path(str(pathlib.Path(__file__).resolve().parent/'scripts/build.py'),run_name='__main__')
