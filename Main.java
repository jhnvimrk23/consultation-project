import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.stream.*;

/** STI College Alabang - Student Consultation Appointment Scheduling System.
 *  Pure JDK 17+ (built-in HTTP server). Run: java Main.java  ->  http://localhost:8080 */
public class Main {
    static class User implements Serializable {
        private static final long serialVersionUID = 4876516633630164443L; // pinned so older consultation.db files still load
        int id; String name, email, hash, role, dept, studentId, department, username, photo, approvedAt, subjects; boolean everyProgram; // dept = program for students
    }
    static class Slot implements Serializable { int id, teacher; String date, start, end; }
    static class Appt implements Serializable {
        private static final long serialVersionUID = -7753460381295080293L; // pinned so older consultation.db files still load
        int id, slot, student; String topic, status; boolean rescheduled; // rescheduled = the teacher moved it to another time
    }
    static class Note implements Serializable { int id, user; String msg, time; boolean read; }
    static class Db implements Serializable {
        private static final long serialVersionUID = -7216912647763153379L; // pinned so older consultation.db files still load
        Map<String, String> roster = new TreeMap<>(); // official student ID -> full name, loaded by the admin
        List<User> users = new ArrayList<>(); List<Slot> slots = new ArrayList<>();
        List<Appt> appts = new ArrayList<>(); List<Note> notes = new ArrayList<>(); int seq = 1;
        Map<String, String> days = new HashMap<>();
        Set<String> seeded = new HashSet<>(); // one-time data additions already applied (null in older files)
    }
    static class Err extends RuntimeException { Err(String m) { super(m); } }

    static Db db = new Db();
    static final Path FILE = Path.of("consultation.db");
    static final Map<String, User> sessions = new HashMap<>();

    // ---------- helpers ----------
    static Map<String, Object> m(Object... kv) {
        var r = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) r.put((String) kv[i], kv[i + 1]);
        return r;
    }
    static String js(Object o) {
        if (o == null) return "null";
        if (o instanceof Map<?, ?> mp) return "{" + mp.entrySet().stream()
                .map(e -> js(String.valueOf(e.getKey())) + ":" + js(e.getValue())).collect(Collectors.joining(",")) + "}";
        if (o instanceof List<?> l) return "[" + l.stream().map(Main::js).collect(Collectors.joining(",")) + "]";
        if (o instanceof Number || o instanceof Boolean) return o.toString();
        StringBuilder b = new StringBuilder("\"");
        for (char c : o.toString().toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                default -> b.append(c < 32 ? ' ' : c);
            }
        }
        return b.append('"').toString();
    }
    static String hash(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(("sti" + s).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new RuntimeException(e); }
    }
    static int id() { return db.seq++; }
    static int num(Map<String, String> f, String k) { try { return Integer.parseInt(f.getOrDefault(k, "0")); } catch (Exception e) { return 0; } }
    static User uid(int i) { return db.users.stream().filter(x -> x.id == i).findFirst().orElse(null); }
    static Slot sid(int i) { return db.slots.stream().filter(x -> x.id == i).findFirst().orElse(null); }
    static boolean active(Appt a) { return a.status.equals("PENDING") || a.status.equals("APPROVED"); }
    static Appt taker(Slot s) { return db.appts.stream().filter(a -> a.slot == s.id && (active(a) || a.status.equals("COMPLETED"))).findFirst().orElse(null); }
    static boolean past(Slot s) { return LocalDateTime.parse(s.date + "T" + s.start).isBefore(LocalDateTime.now()); }
    static boolean overlap(Slot a, Slot b) { return a.date.equals(b.date) && a.start.compareTo(b.end) < 0 && b.start.compareTo(a.end) < 0; }
    static boolean clash(int student, Slot s, Appt except) {
        for (Appt a : db.appts) if (a != except && a.student == student && active(a) && overlap(sid(a.slot), s)) return true;
        return false;
    }
    static String fmt(Slot s) { return s.date + " " + s.start + "-" + s.end; }
    static void note(int user, String msg) {
        Note n = new Note(); n.id = id(); n.user = user; n.msg = msg;
        n.time = LocalDateTime.now().toString().substring(0, 16).replace('T', ' ');
        db.notes.add(n);
    }
    static void save() {
        try (var o = new ObjectOutputStream(Files.newOutputStream(FILE))) { o.writeObject(db); } catch (IOException e) { e.printStackTrace(); }
    }
    static Map<String, Object> userRow(User u) { return m("id", u.id, "name", u.name, "email", u.email, "role", u.role, "dept", u.dept, "studentId", u.studentId == null ? "" : u.studentId, "department", u.department != null && !u.department.isEmpty() ? u.department : (u.role.equals("student") ? (u.dept == null ? "" : u.dept) : ""), "username", u.username == null ? "" : u.username, "photo", u.photo == null ? "" : u.photo); }
    static Map<String, Object> slotRow(Slot s) {
        return m("id", s.id, "date", s.date, "start", s.start, "end", s.end, "taken", taker(s) != null, "past", past(s));
    }
    static Map<String, Object> apptRow(Appt a) {
        Slot s = sid(a.slot); User stu = uid(a.student), tch = s == null ? null : uid(s.teacher); // any of these can be gone after a removal
        return m("id", a.id, "status", a.status, "rescheduled", a.rescheduled, "topic", a.topic, "date", s == null ? "" : s.date, "start", s == null ? "" : s.start, "end", s == null ? "" : s.end,
                "student", stu == null ? "Unknown" : stu.name, "studentDept", stu == null || stu.dept == null ? "" : stu.dept,
                "studentDepartment", stu == null ? "" : (stu.department != null && !stu.department.isEmpty() ? stu.department : (stu.dept == null ? "" : stu.dept)),
                "studentId", stu == null || stu.studentId == null ? "" : stu.studentId, "teacher", tch == null ? "Unknown" : tch.name);
    }
    static Map<String, Object> daysOf(int t) {
        var r = new TreeMap<String, Object>();
        db.days.forEach((k, v) -> { if (k.startsWith(t + "|")) r.put(k.substring(k.indexOf('|') + 1), v); });
        return r;
    }
    static Comparator<Slot> bySlot = Comparator.comparing((Slot s) -> s.date).thenComparing(s -> s.start);

    // ---------- API ----------
    static Object register(Map<String, String> f) {
        String name = f.getOrDefault("name", "").trim(), email = f.getOrDefault("email", "").trim().toLowerCase();
        String pw = f.getOrDefault("password", ""), role = f.getOrDefault("role", ""), dept = f.getOrDefault("dept", "").trim();
        if (name.isEmpty() || !email.contains("@")) throw new Err("Enter your name and a valid email.");
        if (pw.length() < 6) throw new Err("Password must have at least 6 characters.");
        if (!role.equals("student") && !role.equals("teacher")) throw new Err("Choose student or teacher.");
        if (db.users.stream().anyMatch(u -> u.email.equals(email))) throw new Err("That email is already registered.");
        User u = new User(); u.id = id(); u.name = name; u.email = email; u.hash = hash(pw); u.role = role;
        if (role.equals("student")) {
            String sid = f.getOrDefault("studentId", "").trim();
            if (!sid.matches("02000\\d{6}")) throw new Err("Student ID must be 11 digits and start with 02000 (example: 02000123456).");
            if (db.users.stream().anyMatch(x -> sid.equals(x.studentId))) throw new Err("That student ID already has an account.");
            u.studentId = sid; u.dept = dept.isEmpty() ? "ICT" : dept; u.department = u.dept; // department follows the program chosen at sign-up
        } else u.dept = dept.isEmpty() ? "Faculty" : dept; // teachers pick their department
        // New accounts stay "pending_..." until an admin verifies and approves them (see approveaccount).
        u.role = "pending_" + role;
        db.users.add(u); save();
        return m("pending", true, "message", "Account created. An admin must approve your account before you can log in.");
    }
    static Set<String> words(String s) {
        return Arrays.stream(s.toLowerCase().replaceAll("[^\\p{L} ]", " ").trim().split("\\s+")).filter(w -> !w.isEmpty()).collect(Collectors.toSet());
    }
    /** Lenient name check: every word of the shorter name must appear in the longer one (handles "Last, First" and middle names). */
    static boolean sameName(String a, String b) {
        var x = words(a); var y = words(b);
        var small = x.size() <= y.size() ? x : y; var big = small == x ? y : x;
        return small.size() >= 2 && big.containsAll(small);
    }
    static Object login(Map<String, String> f) {
        String email = f.getOrDefault("email", "").trim().toLowerCase(), h = hash(f.getOrDefault("password", ""));
        User u = db.users.stream().filter(x -> x.email.equals(email) && x.hash.equals(h)).findFirst().orElse(null);
        if (u == null) { // a demo account that was removed comes back the moment its demo button is used
            for (String[] d : DEMO) if (d[1].equals(email) && hash(d[2]).equals(h) && db.users.stream().noneMatch(x -> x.email.equals(email))) { u = makeDemo(d); save(); }
        }
        if (u == null) throw new Err("Email or password is incorrect.");
        if (pending(u)) throw new Err("Your account is waiting for admin approval.");
        String t = UUID.randomUUID().toString(); sessions.put(t, u);
        return m("token", t, "user", userRow(u));
    }
    static boolean pending(User u) { return u.role.startsWith("pending_"); }
    /** What the school records say about a pending account. A guide for the admin, not a block. */
    static String record(User u) {
        if (u.studentId == null) return "";
        String official = db.roster.get(u.studentId);
        if (official == null) return "NOT_FOUND";
        return official.isEmpty() || sameName(official, u.name) ? "MATCH" : "NAME_MISMATCH";
    }
    static void need(User u, String role) { if (!u.role.equals(role)) throw new Err("Only " + role + "s can do this."); }

    static Object authed(String r, Map<String, String> f, User u) {
        switch (r) {
            case "me": return userRow(u);
            case "setprofile": {
                String name = f.getOrDefault("username", "").trim(), photo = f.getOrDefault("photo", "");
                if (!name.isEmpty() && !name.matches("[\\p{L}\\p{N}._ ]{3,20}")) throw new Err("Username must be 3 to 20 letters, numbers, spaces, dots or underscores.");
                if (!photo.isEmpty() && (photo.length() > 100_000 || !photo.matches("data:image/jpeg;base64,[A-Za-z0-9+/=]+"))) throw new Err("That picture could not be used.");
                if (!name.isEmpty() && db.users.stream().anyMatch(x -> x != u && name.equalsIgnoreCase(x.username))) throw new Err("That username is taken.");
                String dept = f.getOrDefault("dept", "").trim(); // only teachers may change their department here
                if (u.role.equals("teacher") && !dept.isEmpty() && dept.length() <= 100) u.dept = dept;
                u.username = name; u.photo = photo; save(); return userRow(u);
            }
            case "setdepartment": {
                need(u, "student");
                String d = f.getOrDefault("department", "").trim();
                if (d.isEmpty() || d.length() > 100) throw new Err("Choose your department.");
                u.department = d; save(); return userRow(u);
            }
            case "teachers": {
                List<Object> out = new ArrayList<>();
                for (User t : db.users) if (t.role.equals("teacher")) {
                    var slots = db.slots.stream().filter(s -> s.teacher == t.id && !past(s)).sorted(bySlot).map(Main::slotRow).collect(Collectors.toList());
                    out.add(m("id", t.id, "name", t.name, "email", t.email, "dept", t.dept, "subjects", t.subjects == null ? "" : t.subjects, "everyProgram", t.everyProgram, "slots", slots, "days", daysOf(t.id)));
                }
                return out;
            }
            case "setday": {
                need(u, "teacher");
                String d, st = f.getOrDefault("status", "");
                try { d = LocalDate.parse(f.get("date")).toString(); } catch (Exception e) { throw new Err("Choose a valid date."); }
                if (!st.equals("AUTO") && !st.equals("AVAILABLE") && !st.equals("COMPLICATED") && !st.equals("UNAVAILABLE")) throw new Err("Choose a status.");
                LocalDate from = LocalDate.parse(d), end = from;
                String to = f.getOrDefault("to", "");
                if (!to.isBlank()) { try { end = LocalDate.parse(to); } catch (Exception e) { throw new Err("Choose a valid end date."); } }
                if (end.isBefore(from) || end.isAfter(from.plusDays(366))) throw new Err("The end date must be on or after the start date and within one year.");
                for (LocalDate x = from; !x.isAfter(end); x = x.plusDays(1)) {
                    String key = u.id + "|" + x;
                    if (st.equals("AUTO")) db.days.remove(key); else db.days.put(key, st);
                }
                save(); return m("ok", true);
            }
            case "mydays": need(u, "teacher"); return daysOf(u.id);
            case "myslots":
                need(u, "teacher");
                return db.slots.stream().filter(s -> s.teacher == u.id && !past(s)).sorted(bySlot).map(Main::slotRow).collect(Collectors.toList());
            case "addslot": {
                need(u, "teacher");
                Slot s = new Slot();
                try {
                    s.date = LocalDate.parse(f.get("date")).toString(); s.start = LocalTime.parse(f.get("start")).toString(); s.end = LocalTime.parse(f.get("end")).toString();
                } catch (Exception e) { throw new Err("Enter a valid date, start time and end time."); }
                if (s.start.compareTo(s.end) >= 0) throw new Err("End time must be after start time.");
                if (past(s)) throw new Err("That start time has already passed. Tap \"Start now\" or pick a later start.");
                for (Slot o : db.slots) if (o.teacher == u.id && overlap(o, s)) throw new Err("That overlaps your slot on " + fmt(o) + ".");
                s.id = id(); s.teacher = u.id; db.slots.add(s); save(); return m("ok", true);
            }
            case "delslot": {
                need(u, "teacher");
                Slot s = sid(num(f, "id"));
                if (s == null || s.teacher != u.id) throw new Err("Slot not found.");
                if (taker(s) != null) throw new Err("Cancel or reschedule the appointment on this slot first.");
                db.slots.remove(s); save(); return m("ok", true);
            }
            case "book": {
                need(u, "student");
                Slot s = sid(num(f, "slot")); String topic = f.getOrDefault("topic", "").trim();
                if (s == null) throw new Err("Slot not found.");
                if (topic.isEmpty()) throw new Err("Tell the teacher what the consultation is about.");
                if (past(s)) throw new Err("That time has already passed.");
                if ("UNAVAILABLE".equals(db.days.get(s.teacher + "|" + s.date))) throw new Err("The teacher is unavailable on that date.");
                if (taker(s) != null) throw new Err("Someone just booked that slot. Pick another time.");
                if (clash(u.id, s, null)) throw new Err("You already have an appointment that overlaps this time.");
                Appt a = new Appt(); a.id = id(); a.slot = s.id; a.student = u.id; a.topic = topic; a.status = "PENDING";
                db.appts.add(a); note(s.teacher, u.name + " requested a consultation on " + fmt(s) + ": " + topic);
                save(); return m("ok", true);
            }
            case "appts": {
                Comparator<Appt> c = Comparator.comparing((Appt a) -> sid(a.slot).date).thenComparing(a -> sid(a.slot).start);
                return db.appts.stream().filter(a -> sid(a.slot) != null) // skip appointments whose slot no longer exists
                        .filter(a -> u.role.equals("admin") || (u.role.equals("student") ? a.student == u.id : sid(a.slot).teacher == u.id))
                        .sorted(c).map(Main::apptRow).collect(Collectors.toList());
            }
            case "act": {
                Appt a = db.appts.stream().filter(x -> x.id == num(f, "id")).findFirst().orElseThrow(() -> new Err("Appointment not found."));
                Slot s = sid(a.slot); boolean isT = s.teacher == u.id, isS = a.student == u.id; String act = f.getOrDefault("action", "");
                switch (act) {
                    case "approve", "decline" -> {
                        if (!isT) throw new Err("Only the teacher can respond to a request.");
                        if (!a.status.equals("PENDING")) throw new Err("This request was already answered.");
                        boolean ok = act.equals("approve"); a.status = ok ? "APPROVED" : "DECLINED";
                        note(a.student, u.name + (ok ? " approved" : " declined") + " your consultation on " + fmt(s) + ".");
                    }
                    case "complete" -> { // the teacher closes a consultation that has just finished
                        if (!isT) throw new Err("Only the teacher can mark a consultation as completed.");
                        if (!a.status.equals("APPROVED")) throw new Err("Only an approved consultation can be completed.");
                        a.status = "COMPLETED";
                        note(a.student, u.name + " marked your consultation on " + fmt(s) + " as completed.");
                    }
                    case "cancel" -> {
                        if (!isT && !isS && !u.role.equals("admin")) throw new Err("You cannot cancel this appointment.");
                        if (!active(a)) throw new Err("This appointment is already closed.");
                        a.status = "CANCELLED";
                        if (!isS) note(a.student, "Your consultation on " + fmt(s) + " was cancelled by " + u.name + ".");
                        if (!isT) note(s.teacher, a.student == u.id ? u.name + " cancelled the consultation on " + fmt(s) + "." : "Admin cancelled your consultation on " + fmt(s) + ".");
                    }
                    case "reschedule" -> {
                        if (!isT) throw new Err("Only the teacher can reschedule.");
                        if (!active(a)) throw new Err("This appointment is already closed.");
                        Slot n = sid(num(f, "slot"));
                        if (n == null || n.teacher != u.id) throw new Err("Pick one of your own slots.");
                        if (taker(n) != null || past(n)) throw new Err("That slot is not available.");
                        if (clash(a.student, n, a)) throw new Err("The student has another appointment at that time.");
                        a.slot = n.id; a.status = "APPROVED"; a.rescheduled = true;
                        note(a.student, u.name + " moved your consultation from " + fmt(s) + " to " + fmt(n) + ".");
                    }
                    default -> throw new Err("Unknown action.");
                }
                save(); return m("ok", true);
            }
            case "notes": {
                var l = db.notes.stream().filter(n -> n.user == u.id).sorted(Comparator.comparingInt((Note n) -> n.id).reversed())
                        .map(n -> m("msg", n.msg, "time", n.time, "read", n.read)).collect(Collectors.toList());
                return l;
            }
            case "readnotes": db.notes.stream().filter(n -> n.user == u.id).forEach(n -> n.read = true); save(); return m("ok", true);
            case "stats": {
                if (!u.role.equals("admin")) throw new Err("Admins only.");
                return m("students", db.users.stream().filter(x -> x.role.equals("student")).count(),
                        "teachers", db.users.stream().filter(x -> x.role.equals("teacher")).count(),
                        "pendingAccounts", db.users.stream().filter(Main::pending).count(),
                        "pending", db.appts.stream().filter(a -> a.status.equals("PENDING")).count(),
                        "approved", db.appts.stream().filter(a -> a.status.equals("APPROVED")).count());
            }
            case "roster": {
                need(u, "admin");
                var used = db.users.stream().filter(x -> x.studentId != null).map(x -> x.studentId).collect(Collectors.toSet());
                return db.roster.entrySet().stream().map(e -> m("id", e.getKey(), "name", e.getValue(), "registered", used.contains(e.getKey()))).collect(Collectors.toList());
            }
            case "addroster": {
                need(u, "admin");
                int added = 0, skipped = 0;
                for (String line : f.getOrDefault("text", "").split("\\R")) {
                    if (line.isBlank()) continue;
                    var mt = java.util.regex.Pattern.compile("^\\s*(02000\\d{6})[\\s,;]*(.*)$").matcher(line);
                    if (!mt.matches()) { skipped++; continue; }
                    db.roster.put(mt.group(1), mt.group(2).trim()); added++;
                }
                save(); return m("added", added, "skipped", skipped);
            }
            case "delroster": {
                need(u, "admin");
                String sid = f.getOrDefault("id", "");
                if (db.users.stream().anyMatch(x -> sid.equals(x.studentId))) throw new Err("That student already has an account.");
                db.roster.remove(sid); save(); return m("ok", true);
            }
            case "pendingaccounts": {
                need(u, "admin");
                return db.users.stream().filter(Main::pending).map(x -> { var row = userRow(x); row.put("record", record(x)); return row; }).collect(Collectors.toList());
            }
            case "approveaccount": {
                need(u, "admin");
                User t = pendingUser(f);
                t.role = t.role.substring("pending_".length());
                t.approvedAt = LocalDateTime.now().toString().substring(0, 16).replace('T', ' ');
                note(t.id, "Your account was approved. Welcome!");
                save(); return m("ok", true);
            }
            case "rejectaccount": {
                need(u, "admin");
                db.users.remove(pendingUser(f)); // also frees the email and student ID
                save(); return m("ok", true);
            }
            case "members": { // approved students and teachers, newest approval first
                need(u, "admin");
                Comparator<User> newest = Comparator.comparing((User x) -> x.approvedAt == null ? "" : x.approvedAt).thenComparingInt(x -> x.id);
                return db.users.stream().filter(x -> x.role.equals("student") || x.role.equals("teacher")).sorted(newest.reversed())
                        .map(x -> { var row = userRow(x); row.put("approvedAt", x.approvedAt == null ? "" : x.approvedAt); return row; }).collect(Collectors.toList());
            }
            case "removemember": { // for students who are no longer enrolled and teachers who are no longer employed
                need(u, "admin");
                User t = uid(num(f, "id"));
                if (t == null || !(t.role.equals("student") || t.role.equals("teacher"))) throw new Err("That member no longer exists.");
                removeMember(t); save(); return m("ok", true);
            }
            default: throw new Err("Unknown request.");
        }
    }
    /** Deletes a member and everything tied to them, and tells the people whose consultations were cancelled. */
    static void removeMember(User t) {
        boolean teacher = t.role.equals("teacher");
        Set<Integer> mine = db.slots.stream().filter(s -> s.teacher == t.id).map(s -> s.id).collect(Collectors.toSet());
        for (Appt a : new ArrayList<>(db.appts)) {
            if (!(teacher ? mine.contains(a.slot) : a.student == t.id)) continue;
            Slot s = sid(a.slot);
            if (active(a) && s != null) {
                if (teacher) note(a.student, "Your consultation on " + fmt(s) + " was cancelled because " + t.name + " is no longer with the school.");
                else note(s.teacher, "The consultation on " + fmt(s) + " was cancelled because " + t.name + " is no longer enrolled.");
            }
            db.appts.remove(a);
        }
        db.slots.removeIf(s -> s.teacher == t.id);
        db.days.keySet().removeIf(k -> k.startsWith(t.id + "|"));
        db.notes.removeIf(n -> n.user == t.id);
        sessions.values().removeIf(x -> x.id == t.id); // log them out right away
        db.users.remove(t); // also frees the email and student ID
    }
    static User pendingUser(Map<String, String> f) {
        int id = num(f, "id");
        return db.users.stream().filter(x -> x.id == id && pending(x)).findFirst()
                .orElseThrow(() -> new Err("That account request no longer exists."));
    }

    // ---------- forgot password ----------
    static class Otp { String code; long sent, expires, windowStart; int tries, count; }
    static final Map<String, Otp> otps = new HashMap<>(); // kept in memory only
    static String mailUser = System.getenv().getOrDefault("MAIL_USER", "");
static String mailPass = System.getenv().getOrDefault("MAIL_PASS", "");

    /** Reads mail.properties (gmail=..., apppassword=...) or the GMAIL_USER / GMAIL_APP_PASSWORD variables. */
    static void loadMail() {
        var p = new Properties();
        Path file = Path.of("mail.properties");
        if (Files.exists(file)) try (var in = Files.newBufferedReader(file)) { p.load(in); } catch (IOException e) { e.printStackTrace(); }
        mailUser = p.getProperty("gmail", System.getenv().getOrDefault("GMAIL_USER", "")).trim();
        mailPass = p.getProperty("apppassword", System.getenv().getOrDefault("GMAIL_APP_PASSWORD", "")).replace(" ", "");
    }
    static Object forgot(Map<String, String> f) {
        String email = f.getOrDefault("email", "").trim().toLowerCase();
        if (!email.matches("[^\\s<>]+@[^\\s<>]+\\.[^\\s<>]+")) throw new Err("Enter a valid email.");
        if (mailUser.isEmpty() || mailPass.isEmpty()) throw new Err("Email sending is not set up yet. Please contact the admin.");
        long now = System.currentTimeMillis();
        Otp o = otps.computeIfAbsent(email, k -> new Otp());
        if (now - o.sent < 60_000) throw new Err("Please wait a minute before asking for another code.");
        if (now - o.windowStart > 3_600_000) { o.windowStart = now; o.count = 0; }
        if (o.count >= 5) throw new Err("Too many codes requested. Try again in an hour.");
        o.sent = now; o.count++;
        if (db.users.stream().anyMatch(u -> u.email.equals(email))) {
            String code = String.format("%06d", new java.security.SecureRandom().nextInt(1_000_000));
            o.code = code; o.expires = now + 600_000; o.tries = 0;
            new Thread(() -> { // do not hold up other users while Gmail answers
                try { sendMail(email, "Your password reset code", "Your code is " + code + "\r\n\r\nIt expires in 10 minutes. If you did not ask for it, ignore this email."); }
                catch (Exception e) { System.out.println("Could not send email: " + e.getMessage()); }
            }).start();
        }
        // Same answer either way, so nobody can find out which emails are registered.
        return m("message", "If that email has an account, a 6-digit code was sent to it.");
    }
    static Object reset(Map<String, String> f) {
        String email = f.getOrDefault("email", "").trim().toLowerCase(), pw = f.getOrDefault("password", "");
        if (pw.length() < 6) throw new Err("Password must have at least 6 characters.");
        Otp o = otps.get(email);
        if (o == null || o.code == null || System.currentTimeMillis() > o.expires || o.tries >= 5)
            throw new Err("That code is wrong or expired. Request a new one.");
        if (!o.code.equals(f.getOrDefault("code", "").trim())) { o.tries++; throw new Err("That code is wrong or expired. Request a new one."); }
        User u = db.users.stream().filter(x -> x.email.equals(email)).findFirst().orElseThrow(() -> new Err("Account not found."));
        u.hash = hash(pw); o.code = null;
        sessions.values().removeIf(x -> x == u); // sign out other devices
        save();
        return m("message", "Password changed. You can now log in.");
    }
    /** Sends a plain text email through Gmail over SSL. No extra libraries needed. */
    static void sendMail(String to, String subject, String body) throws IOException {
        try (var s = (javax.net.ssl.SSLSocket) javax.net.ssl.SSLSocketFactory.getDefault().createSocket("smtp.gmail.com", 465)) {
            var params = s.getSSLParameters(); params.setEndpointIdentificationAlgorithm("HTTPS"); s.setSSLParameters(params);
            s.setSoTimeout(15_000);
            var in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            var out = s.getOutputStream();
            Base64.Encoder b64 = Base64.getEncoder();
            smtp(in, out, null, "220");
            smtp(in, out, "EHLO localhost", "250");
            smtp(in, out, "AUTH LOGIN", "334");
            smtp(in, out, b64.encodeToString(mailUser.getBytes(StandardCharsets.UTF_8)), "334");
            smtp(in, out, b64.encodeToString(mailPass.getBytes(StandardCharsets.UTF_8)), "235");
            smtp(in, out, "MAIL FROM:<" + mailUser + ">", "250");
            smtp(in, out, "RCPT TO:<" + to + ">", "250");
            smtp(in, out, "DATA", "354");
            smtp(in, out, "From: STI Consultation System <" + mailUser + ">\r\nTo: <" + to + ">\r\nSubject: " + subject
                    + "\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n" + body + "\r\n.", "250");
            smtp(in, out, "QUIT", "221");
        }
    }
    static void smtp(BufferedReader in, OutputStream out, String line, String expect) throws IOException {
        if (line != null) { out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8)); out.flush(); }
        String reply;
        do { reply = in.readLine(); } while (reply != null && reply.length() > 3 && reply.charAt(3) == '-');
        if (reply == null || !reply.startsWith(expect)) throw new IOException("Gmail replied: " + reply);
    }

    // ---------- HTTP ----------
    static Map<String, String> form(HttpExchange ex) throws IOException {
        Map<String, String> f = new HashMap<>();
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        for (String kv : body.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0) f.put(URLDecoder.decode(kv.substring(0, i), StandardCharsets.UTF_8), URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
        }
        return f;
    }
    static void send(HttpExchange ex, int code, String type, byte[] b) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        ex.sendResponseHeaders(code, b.length);
        try (var o = ex.getResponseBody()) { o.write(b); }
    }
    static synchronized void handle(HttpExchange ex) throws IOException {
        String p = ex.getRequestURI().getPath();
        if (!p.startsWith("/api/")) {
            Path page = Path.of("index.html");
            if (Files.exists(page)) send(ex, 200, "text/html", Files.readAllBytes(page));
            else send(ex, 404, "text/plain", "index.html not found. Run from the project folder.".getBytes());
            return;
        }
        try {
            Map<String, String> f = form(ex); String r = p.substring(5); Object out;
            if (r.equals("register")) out = register(f);
            else if (r.equals("login")) out = login(f);
            else if (r.equals("forgot")) out = forgot(f);
            else if (r.equals("reset")) out = reset(f);
            else {
                User u = sessions.get(ex.getRequestHeaders().getFirst("X-Token"));
                if (u == null) { send(ex, 401, "application/json", js(m("error", "Please log in again.")).getBytes(StandardCharsets.UTF_8)); return; }
                out = authed(r, f, u);
            }
            send(ex, 200, "application/json", js(out).getBytes(StandardCharsets.UTF_8));
        } catch (Err e) {
            send(ex, 400, "application/json", js(m("error", e.getMessage())).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            e.printStackTrace();
            send(ex, 500, "application/json", js(m("error", "Something went wrong on the server.")).getBytes(StandardCharsets.UTF_8));
        }
    }

    static final String[][] DEMO = {{"Authorized Admin", "admin@sti.edu", "admin123", "admin", "Administration"},
            {"John Lloyd Deang", "teacher@sti.edu", "teacher123", "teacher", "Bachelor of Science in Information Technology"},
            {"Juan Dela Cruz", "student@sti.edu", "student123", "student", "BSIT"}};

    /** Creates one demo account (with its slots). Not saved here: the caller saves. */
    static User makeDemo(String[] x) {
        String[][] times = {{"09:00", "10:00"}, {"13:00", "14:00"}, {"15:00", "16:00"}};
        User u = new User(); u.id = id(); u.name = x[0]; u.email = x[1]; u.hash = hash(x[2]); u.role = x[3]; u.dept = x[4];
        if (u.role.equals("student")) { u.studentId = "02000123456"; db.roster.putIfAbsent(u.studentId, u.name); }
        db.users.add(u);
        if (u.role.equals("teacher")) for (int d = 1; d <= 3; d++) for (String[] tm : times) {
            Slot s = new Slot(); s.id = id(); s.teacher = u.id; s.date = LocalDate.now().plusDays(d).toString(); s.start = tm[0]; s.end = tm[1]; db.slots.add(s);
        }
        if (u.email.equals("teacher@sti.edu")) {
            db.days.put(u.id + "|" + LocalDate.now().plusDays(2), "COMPLICATED");
            db.days.put(u.id + "|" + LocalDate.now().plusDays(3), "UNAVAILABLE");
        }
        return u;
    }
    /** First run only: creates the demo accounts. */
    static void seed() {
        if (!db.users.isEmpty()) return;
        for (String[] x : DEMO) makeDemo(x);
        save();
    }

    /** Brings older database files up to date and makes sure the demo student has an official ID. */
    static void migrate() {
        if (db.roster == null) db.roster = new TreeMap<>();
        for (User x : db.users) if (x.role.equals("admin") && x.name.equals("Registrar Admin")) x.name = "Authorized Admin";
        for (User x : db.users) if (x.email.equals("student@sti.edu") && x.studentId == null) { x.studentId = "02000123456"; db.roster.putIfAbsent(x.studentId, x.name); }
        if (db.seeded == null) db.seeded = new HashSet<>();
        keepOnlyDeang();
        db.appts.removeIf(a -> sid(a.slot) == null || uid(a.student) == null || uid(sid(a.slot).teacher) == null); // orphans caused the "went wrong" error
        panel();
        save();
    }

    /** The thesis panelists. John Renaund Baybay is the demo teacher (teacher@sti.edu). All passwords: teacher123. */
    static final String[][] PANEL = {}; // no extra panelists: John Lloyd Deang is the only teacher
    static void addSlots(User t, int days) {
        String[][] times = {{"09:00", "10:00"}, {"13:00", "14:00"}, {"15:00", "16:00"}};
        for (int d = 1; d <= days; d++) for (String[] tm : times) {
            String date = LocalDate.now().plusDays(d).toString();
            if (db.slots.stream().anyMatch(s -> s.teacher == t.id && s.date.equals(date) && s.start.equals(tm[0]))) continue;
            Slot s = new Slot(); s.id = id(); s.teacher = t.id; s.date = date; s.start = tm[0]; s.end = tm[1]; db.slots.add(s);
        }
    }
    /** Adds the panelist accounts once, and gives a panelist new slots if every slot has passed. */
    static void panel() {
        if (db.seeded == null) db.seeded = new HashSet<>();
        for (User t : db.users) if (t.role.equals("teacher")) { // give a teacher new slots if every slot has passed
            boolean future = db.slots.stream().anyMatch(s -> s.teacher == t.id && !past(s));
            if (!future) addSlots(t, 14);
        }
    }

    /** One time: John Lloyd Deang stays as the only teacher; every other teacher and everything tied to them is removed. */
    static void keepOnlyDeang() {
        if (!db.seeded.add("only-deang")) return;
        User keep = db.users.stream().filter(x -> x.role.equals("teacher") && x.name.toLowerCase().contains("deang")).findFirst().orElse(null);
        if (keep == null) keep = db.users.stream().filter(x -> x.role.equals("teacher") && x.email.equals("teacher@sti.edu")).findFirst().orElse(null);
        if (keep == null) keep = makeDemo(DEMO[1]);
        if (!keep.name.toLowerCase().contains("deang")) keep.name = "John Lloyd Deang";
        for (User t : new ArrayList<>(db.users)) if (t.role.equals("teacher") && t != keep) removeMember(t);
    }

    public static void main(String[] args) throws Exception {
        if (Files.exists(FILE)) try (var i = new ObjectInputStream(Files.newInputStream(FILE))) { db = (Db) i.readObject(); } catch (Exception e) { System.out.println("Starting with a fresh database."); }
        if (db.roster == null) db.roster = new TreeMap<>();
        seed(); migrate(); loadMail();
        if (mailUser.isEmpty() || mailPass.isEmpty()) System.out.println("Forgot password is off: fill in mail.properties to turn it on.");
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));
        HttpServer srv = HttpServer.create(new InetSocketAddress(port), 0);
        srv.createContext("/", Main::handle); srv.start();
        System.out.println("STI Consultation Scheduler running at http://localhost:" + port);
    }
}