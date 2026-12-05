#!/usr/bin/env python3
"""Build a LimitChime offline map from a regional OSM extract, never inferred limits."""
import argparse
from contextlib import closing
from math import ceil, cos, floor, hypot, isfinite, radians
from pathlib import Path
import re
import sqlite3
import tempfile
import xml.etree.ElementTree as ET

APP_ID = int.from_bytes(b"LCOM", "big")
SCHEMA_VERSION = 1
TILE = .002
MAX_BYTES = 512 * 1024 * 1024
NUMBER = re.compile(r"([0-9]{1,3})(?:\s*km/h)?", re.IGNORECASE)
NON_CAR = {"steps", "footway", "cycleway", "path", "pedestrian", "corridor",
           "bridleway", "proposed", "construction", "raceway", "busway", "platform"}
SCHEMA = """
CREATE TABLE segments (
    id INTEGER PRIMARY KEY,
    road INTEGER NOT NULL,
    ax REAL NOT NULL, ay REAL NOT NULL, bx REAL NOT NULL, by REAL NOT NULL,
    f INTEGER, b INTEGER,
    direction INTEGER NOT NULL CHECK (direction IN (-1, 0, 1))
);
CREATE TABLE tiles (
    x INTEGER NOT NULL, y INTEGER NOT NULL, segment INTEGER NOT NULL
);
"""


def direction(tags):
    value = tags.get("oneway", "").lower()
    if value == "-1":
        return -1
    if value in {"yes", "1", "true"}:
        return 1
    if value == "no":
        return 0
    return int(tags.get("junction") == "roundabout" or tags.get("highway") == "motorway")


def static_speed(tags, travel):
    for k in tags:
        base, *parts = k.split(":")
        if base != "maxspeed" or not {"conditional", "lanes", "variable"}.intersection(parts):
            continue
        matching = {"forward", "backward"}.intersection(parts)
        if not matching or travel in matching:
            return None
    raw = tags.get(f"maxspeed:{travel}", tags.get("maxspeed", ""))
    match = NUMBER.fullmatch(raw.strip())
    if not match:
        return None
    n = int(match[1])
    return n if 1 <= n <= 160 else None


def accepted(tags):
    highway = tags.get("highway")
    if not highway or highway in NON_CAR or tags.get("area") == "yes":
        return False
    # Keep restricted/untagged motor ways as unknown candidates instead of
    # misidentifying nearby through lanes. Skip only a clear motor-car ban.
    return tags.get("motorcar", tags.get("motor_vehicle", "")) != "no"


def valid(point):
    return point is not None and all(isfinite(x) for x in point) and abs(point[0]) < 179.99 and abs(point[1]) < 85


def store_way(db, road, points, tags):
    if not accepted(tags):
        return 0
    f = static_speed(tags, "forward")
    b = static_speed(tags, "backward")
    oneway = direction(tags)
    if (tags.get("oneway") in {"reversible", "alternating"} or "oneway:conditional" in tags
            or tags.get("access") in {"private", "no", "destination"}
            or tags.get("motor_vehicle") in {"private", "destination"}
            or tags.get("motorcar") in {"private", "destination"}):
        f = b = None
    count = 0
    for first, last in zip(points, points[1:]):
        if not valid(first) or not valid(last):
            continue
        ax, ay = first
        bx, by = last
        dx, dy = bx - ax, by - ay
        mid_lat = (ay + by) / 2
        meters = hypot(dx * cos(radians(mid_lat)), dy) * 111_195
        if not 0.5 <= meters <= 20_000 or abs(dx) >= .5:
            continue
        # Subdivide long segments before adding their bounding tiles. This
        # bounds index duplication without creating a different road identity.
        parts = max(1, ceil(meters / 350), ceil(abs(dx) / .004), ceil(abs(dy) / .004))
        for i in range(parts):
            sx, sy = ax + dx * i / parts, ay + dy * i / parts
            ex, ey = ax + dx * (i + 1) / parts, ay + dy * (i + 1) / parts
            row = db.execute("INSERT INTO segments (road,ax,ay,bx,by,f,b,direction) VALUES (?,?,?,?,?,?,?,?)",
                             (road, sx, sy, ex, ey, f, b, oneway))
            tiles = (
                (x, y, row.lastrowid)
                for x in range(floor(min(sx, ex)/TILE), floor(max(sx, ex)/TILE)+1)
                for y in range(floor(min(sy, ey)/TILE), floor(max(sy, ey)/TILE)+1)
            )
            db.executemany("INSERT INTO tiles VALUES (?,?,?)", tiles)
            count += 1
    return count


def osm_objects(path, tag):
    tree = ET.iterparse(path, events=("start", "end"))
    _, root = next(tree)
    if root.tag != "osm":
        raise ValueError("Se esperaba un extracto OSM XML.")
    for event, elem in tree:
        if event == "end" and elem.tag in {"node", "way", "relation"}:
            if elem.tag == tag:
                yield elem
            root.clear()


def import_xml(db, source):
    db.execute("CREATE TEMP TABLE nodes (id INTEGER PRIMARY KEY, lon REAL NOT NULL, lat REAL NOT NULL)")
    db.executemany("INSERT OR REPLACE INTO nodes VALUES (?,?,?)", (
        (int(n.attrib["id"]), float(n.attrib["lon"]), float(n.attrib["lat"]))
        for n in osm_objects(source, "node") if "lon" in n.attrib and "lat" in n.attrib
    ))
    count = 0
    query = "SELECT lon,lat FROM nodes WHERE id=?"
    for way in osm_objects(source, "way"):
        tags = {t.attrib["k"]: t.attrib["v"] for t in way if t.tag == "tag"}
        if not accepted(tags):
            continue
        points = [db.execute(query, (int(n.attrib["ref"]),)).fetchone() for n in way if n.tag == "nd"]
        count += store_way(db, int(way.attrib["id"]), points, tags)
    return count


def import_pbf(db, source, cache_dir):
    try:
        import osmium
    except ImportError as exc:
        raise ValueError("PBF requiere pyosmium: python3 -m pip install osmium") from exc

    class Handler(osmium.SimpleHandler):
        count = 0

        def way(self, way):
            tags = dict(way.tags)
            if accepted(tags):
                points = [(n.lon, n.lat) if n.location.valid() else None for n in way.nodes]
                self.count += store_way(db, way.id, points, tags)

    handler = Handler()
    storage = Path(cache_dir)/"nodes.index"
    handler.apply_file(str(source), locations=True, idx=f"sparse_file_array,{storage}")
    return handler.count


def build(source, destination):
    source, destination = Path(source), Path(destination)
    if source.resolve() == destination.resolve():
        raise ValueError("El origen y el destino deben ser distintos.")
    suffix = source.suffix.lower()
    if suffix not in {".osm", ".xml", ".pbf"}:
        raise ValueError("Usa un extracto .osm, .xml o .pbf.")
    with tempfile.TemporaryDirectory(prefix="limitchime-", dir=destination.parent) as temp:
        path = Path(temp)/"pack.sqlite"
        with closing(sqlite3.connect(path)) as db:
            db.execute("PRAGMA temp_store=FILE")
            db.execute(f"PRAGMA application_id={APP_ID}")
            db.execute(f"PRAGMA user_version={SCHEMA_VERSION}")
            db.executescript(SCHEMA)
            count = import_pbf(db, source, temp) if suffix == ".pbf" else import_xml(db, source)
            if not count:
                raise ValueError("El extracto no contiene tramos de carretera válidos.")
            db.execute("CREATE INDEX tiles_by_position ON tiles(x,y,segment)")
            db.commit()
            if db.execute("PRAGMA quick_check(1)").fetchone() != ("ok",):
                raise ValueError("La base SQLite generada no pasó la comprobación.")
        if path.stat().st_size > MAX_BYTES:
            raise ValueError("El mapa supera 512 MB; genera un extracto regional más pequeño.")
        path.replace(destination)
        return count


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("source", type=Path)
    cli.add_argument("destination", type=Path)
    args = cli.parse_args()
    try:
        print(f"{build(args.source,args.destination)} tramos guardados en {args.destination}")
    except (OSError, sqlite3.Error, ET.ParseError, ValueError) as error:
        cli.exit(1, f"Error: {error}\n")
