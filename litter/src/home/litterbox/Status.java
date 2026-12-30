package home.litterbox;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One report from the litter-box sensor: its /api JSON or a message on its event stream. */
final class Status {
  int fw, since, thr, today, paused, vacOk, vacFail, rssi;
  int pir, test, testHits;  // motion sensor now; seconds left of a motion test; triggers during it
  long boot, up, now, changed, total, lastVisit;
  double rate = -1, eta = -1;
  boolean inVisit;
  String status = "", last = "";
  Rules rules = new Rules();
  int[] days;          // visits per day, [0] = today (only in /api replies)
  long[][] hist;       // past changes {start, end, visits}, newest first
  long[] logT;
  String[] logM;
  final long receivedAt = System.currentTimeMillis();

  /** The sensor's rules, as it sends and takes them (/settings?key=value). */
  static final class Rules {
    int thr = 40, vac = 1, quiet = 5, cool = 60, ignore = 30, gap = 3, cpause = 10, night = 1, ns = 21 * 60, ne = 6 * 60 + 45;

    static Rules from(JSONObject o) {
      Rules r = new Rules();
      if (o == null) return r;
      r.thr = o.optInt("thr", r.thr); r.vac = o.optInt("vac", r.vac); r.quiet = o.optInt("quiet", r.quiet);
      r.cool = o.optInt("cool", r.cool); r.ignore = o.optInt("ignore", r.ignore); r.gap = o.optInt("gap", r.gap);
      r.cpause = o.optInt("cpause", r.cpause); r.night = o.optInt("night", r.night);
      r.ns = o.optInt("ns", r.ns); r.ne = o.optInt("ne", r.ne);
      return r;
    }

    String query() {
      return "thr=" + thr + "&vac=" + vac + "&quiet=" + quiet + "&cool=" + cool + "&ignore=" + ignore + "&gap=" + gap
          + "&cpause=" + cpause + "&night=" + night + "&ns=" + ns + "&ne=" + ne;
    }
  }

  static Status parse(String json) throws JSONException {
    JSONObject o = new JSONObject(json);
    if (!o.has("total") || !o.has("since")) throw new JSONException("not a litter-box report");
    Status s = new Status();
    s.fw = o.optInt("fw"); s.boot = o.optLong("boot"); s.up = o.optLong("up"); s.now = o.optLong("now");
    s.since = o.optInt("since"); s.thr = Math.max(1, o.optInt("thr", 40)); s.changed = o.optLong("changed");
    s.total = o.optLong("total"); s.today = o.optInt("today"); s.lastVisit = o.optLong("last_visit");
    s.rate = o.optDouble("rate", -1); s.eta = o.optDouble("eta", -1); s.inVisit = o.optBoolean("in_visit");
    s.status = o.optString("status"); s.paused = o.optInt("paused"); s.last = o.optString("last");
    s.vacOk = o.optInt("vac_ok"); s.vacFail = o.optInt("vac_fail"); s.rssi = o.optInt("rssi");
    s.pir = o.optInt("pir"); s.test = o.optInt("test"); s.testHits = o.optInt("test_hits");
    s.rules = Rules.from(o.optJSONObject("rules"));
    JSONArray d = o.optJSONArray("days");
    if (d != null) {
      s.days = new int[d.length()];
      for (int i = 0; i < d.length(); i++) s.days[i] = d.optInt(i);
    }
    JSONArray h = o.optJSONArray("hist");
    if (h != null) {
      s.hist = new long[h.length()][];
      for (int i = 0; i < h.length(); i++) {
        JSONObject e = h.getJSONObject(i);
        s.hist[i] = new long[] {e.optLong("s"), e.optLong("e"), e.optLong("v")};
      }
    }
    JSONArray l = o.optJSONArray("log");
    if (l != null) {
      s.logT = new long[l.length()];
      s.logM = new String[l.length()];
      for (int i = 0; i < l.length(); i++) {
        JSONObject e = l.getJSONObject(i);
        s.logT[i] = e.optLong("t");
        s.logM[i] = e.optString("m");
      }
    }
    return s;
  }

  /** Keeps the day chart, history and log of an older full report when this one is a short stream message. */
  Status withDetailsFrom(Status old) {
    if (old != null && old.boot == boot) {
      if (days == null && old.days != null) {
        days = old.days.clone();
        if (days.length > 0) days[0] = today;
      }
      if (hist == null) hist = old.hist;
      if (logT == null) { logT = old.logT; logM = old.logM; }
    }
    return this;
  }

  boolean due() { return since >= thr; }
}
