"""
Display names for the boundary levels the ITN report groups by.

The ITN pipeline aggregates at the boundary level read from
Data.boundaryHierarchy.district / .lga (the "area") under .province / .state
(the "region"). Nigeria calls these LGA / State-or-Province, Liberia calls them
District / County, Chad calls them District / Province. Only the WORDS shown to
readers change here; the data, the queries and the column order do not.

Resolution, first match wins (same pattern as cdd_role / itn_scanner):
  1. sheet / MDMS column  area_label, region_label        (per campaign)
  2. TENANT_LABELS below (fixed in code per tenant, e.g. Liberia)
  3. DST_AREA_LABEL, DST_REGION_LABEL (dst_config env)     (per deployment)
  4. DEFAULT_AREA_LABEL "LGA", DEFAULT_REGION_LABEL "Province"
     (the wording every report used before this setting existed)
"""
import os
import re

DEFAULT_AREA_LABEL = "LGA"
DEFAULT_REGION_LABEL = "Province"

# Name of the main area tab in the performance Excel before this setting
# existed. Readers still accept it so older files and checkpoints load.
LEGACY_ALL_TAB = "ALL LGAS"

_SHEET_BAD_CHARS = re.compile(r"[\[\]:*?/\\]")

# Tenants whose level names are fixed in code (step 2 above).
TENANT_LABELS = {
    "liberia": {"area_label": "District", "region_label": "County"},
}


def _pick(cfg, key, env_key, default):
    cfg = cfg or {}
    tenant = str(cfg.get("tenant") or "").strip().lower()
    return (str(cfg.get(key) or "").strip()
            or TENANT_LABELS.get(tenant, {}).get(key, "")
            or os.getenv(env_key, "").strip()
            or default)


def area_label(cfg=None) -> str:
    """Singular name of the area level, e.g. LGA, District."""
    return _pick(cfg, "area_label", "DST_AREA_LABEL", DEFAULT_AREA_LABEL)


def region_label(cfg=None) -> str:
    """Singular name of the level above the area, e.g. Province, County."""
    return _pick(cfg, "region_label", "DST_REGION_LABEL", DEFAULT_REGION_LABEL)


def plural(label: str) -> str:
    """LGA -> LGAs, District -> Districts, County -> Counties."""
    if not label:
        return label
    if label.isupper():
        return label + "s"
    if label.endswith("y") and len(label) > 1 and label[-2].lower() not in "aeiou":
        return label[:-1] + "ies"
    if label.endswith(("s", "x", "z", "ch", "sh")):
        return label + "es"
    return label + "s"


def all_tab_name(cfg=None) -> str:
    """Main tab of the performance Excel, e.g. ALL LGAS, ALL DISTRICTS.
    Excel allows at most 31 characters and no []:*?/\\ in a sheet name."""
    name = _SHEET_BAD_CHARS.sub(" ", f"ALL {plural(area_label(cfg)).upper()}")
    return name[:31].strip()


def find_all_tab(sheetnames):
    """The main area tab of a performance Excel, whatever label wrote it.
    analyze_itn creates it first, so the first sheet starting with 'ALL '
    is it; the legacy name is checked first for older files."""
    if LEGACY_ALL_TAB in sheetnames:
        return LEGACY_ALL_TAB
    for name in sheetnames:
        if name.upper().startswith("ALL "):
            return name
    return None
