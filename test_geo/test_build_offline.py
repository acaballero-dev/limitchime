from pathlib import Path
import sqlite3
import tempfile
import unittest

from tools.build_offline import APP_ID, SCHEMA_VERSION, build, static_speed

FIXTURE = """<osm version="0.6">
  <way id="101"><nd ref="1"/><nd ref="2"/><tag k="highway" v="residential"/><tag k="maxspeed" v="30"/></way>
  <node id="1" lat="10.0000" lon="20.0000"/>
  <node id="2" lat="10.0000" lon="20.0010"/>
  <node id="3" lat="10.0001" lon="20.0000"/>
  <node id="4" lat="10.0001" lon="20.0010"/>
  <node id="5" lat="10.0010" lon="20.0055"/>
  <way id="102"><nd ref="3"/><nd ref="4"/><tag k="highway" v="service"/></way>
  <way id="103"><nd ref="2"/><nd ref="5"/><tag k="highway" v="secondary"/><tag k="oneway" v="-1"/>
    <tag k="maxspeed" v="50"/><tag k="maxspeed:backward" v="40"/></way>
  <way id="104"><nd ref="2"/><nd ref="5"/><tag k="highway" v="footway"/></way>
  <way id="105"><nd ref="1"/><nd ref="999"/><nd ref="2"/><tag k="highway" v="residential"/></way>
  <way id="106"><nd ref="1"/><nd ref="2"/><tag k="highway" v="service"/>
    <tag k="maxspeed" v="20"/><tag k="access" v="private"/></way>
</osm>"""


class TestSpeed(unittest.TestCase):
    def test_explicit_and_direction(self):
        tags = {"maxspeed": "50 km/h", "maxspeed:backward": "40"}
        self.assertEqual(static_speed(tags, "forward"), 50)
        self.assertEqual(static_speed(tags, "backward"), 40)
        tags["maxspeed:forward:conditional"] = "30 @ (wet)"
        self.assertIsNone(static_speed(tags, "forward"))
        self.assertEqual(static_speed(tags, "backward"), 40)

    def test_no_invented_limits(self):
        for tags in ({"highway": "residential"}, {"maxspeed": "ES:urban"},
                     {"maxspeed": "none"}, {"maxspeed": "signals"}, {"maxspeed": "30 mph"},
                     {"maxspeed": "50", "maxspeed:lanes": "30|50"},
                     {"maxspeed": "50", "maxspeed:variable": "yes"}):
            self.assertIsNone(static_speed(tags, "forward"))


class TestImport(unittest.TestCase):
    def test_package_tiles_and_uncertain_roads(self):
        with tempfile.TemporaryDirectory() as tmp:
            src, dst = Path(tmp)/"source.osm", Path(tmp)/"map.sqlite"
            src.write_text(FIXTURE)
            self.assertGreater(build(src,dst),4)
            self.assertFalse((Path(tmp)/"map.sqlite-wal").exists())
            with sqlite3.connect(dst) as db:
                self.assertEqual(db.execute("PRAGMA application_id").fetchone()[0],APP_ID)
                self.assertEqual(db.execute("PRAGMA user_version").fetchone()[0],SCHEMA_VERSION)
                speeds = db.execute("SELECT DISTINCT road,f,b,direction FROM segments ORDER BY road").fetchall()
                self.assertEqual(speeds,[(101,30,30,0), (102,None,None,0), (103,50,40,-1), (106,None,None,0)])
                h = db.execute("SELECT COUNT(*) FROM tiles WHERE x=10000 AND y=5000").fetchone()[0]
                self.assertGreaterEqual(h, 2)

    def test_pbf_when_osmium_is_installed(self):
        try:
            import osmium
        except ModuleNotFoundError:
            self.skipTest("pyosmium is optional")
        with tempfile.TemporaryDirectory() as tmp:
            src, dst = Path(tmp)/"source.osm.pbf", Path(tmp)/"map.sqlite"
            with osmium.SimpleWriter(str(src)) as writer:
                writer.add_node(osmium.osm.mutable.Node(id=1, location=(20, 10)))
                writer.add_node(osmium.osm.mutable.Node(id=2, location=(20.001, 10)))
                writer.add_way(osmium.osm.mutable.Way(id=100, nodes=[1, 2],
                    tags={"highway": "residential", "maxspeed": "30"}))
            self.assertEqual(build(src, dst), 1)
            with sqlite3.connect(dst) as db:
                self.assertEqual(db.execute("SELECT f,b FROM segments").fetchall(), [(30, 30)])

    def test_failed_build_preserves_existing_pack(self):
        with tempfile.TemporaryDirectory() as tmp:
            src, dst = Path(tmp)/"source.osm", Path(tmp)/"map.sqlite"
            src.write_text('<osm version="0.6" />')
            dst.write_bytes(b"existing")
            with self.assertRaises(ValueError):
                build(src, dst)
            self.assertEqual(dst.read_bytes(),b"existing")
