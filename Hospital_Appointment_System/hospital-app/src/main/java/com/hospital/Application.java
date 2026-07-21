package com.hospital;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

@SpringBootApplication
@RestController
@RequestMapping("/api")
public class Application {

    private static final String DB_URL = "jdbc:sqlite:hospital.db";
    private static final String REPORTS_DIR = "reports";

    private static final Pattern TIME_RE = Pattern.compile("^([01]\\d|2[0-3]):([0-5]\\d)$");
    private static final Pattern DATE_RE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern INDIA_PHONE_RE = Pattern.compile("^[6-9]\\d{9}$");

    public static void main(String[] args) {
        initDatabase();
        SpringApplication.run(Application.class, args);
    }

    private static Connection getConnection() throws SQLException {
        return DriverManager.getConnection(DB_URL);
    }

    private static void initDatabase() {
        new File(REPORTS_DIR).mkdirs();
        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE IF NOT EXISTS doctors (" +
                    "id TEXT PRIMARY KEY, name TEXT NOT NULL, specialization TEXT NOT NULL, " +
                    "workStart TEXT DEFAULT '09:00', workEnd TEXT DEFAULT '17:00')");

            stmt.execute("CREATE TABLE IF NOT EXISTS patients (" +
                    "id TEXT PRIMARY KEY, name TEXT NOT NULL, age INTEGER NOT NULL, " +
                    "phone TEXT NOT NULL, address TEXT NOT NULL, problem TEXT NOT NULL)");

            stmt.execute("CREATE TABLE IF NOT EXISTS appointments (" +
                    "id TEXT PRIMARY KEY, doctorId TEXT NOT NULL, patientId TEXT NOT NULL, " +
                    "doctorName TEXT, patientName TEXT, date TEXT NOT NULL, time TEXT NOT NULL, " +
                    "reason TEXT, status TEXT DEFAULT 'booked', createdAt TEXT NOT NULL)");
        } catch (SQLException e) {
            throw new RuntimeException("Database init error: ", e);
        }
    }

    private synchronized String generateNextId(String tableName, String prefix) {
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT id FROM " + tableName)) {
            int maxNum = 0;
            while (rs.next()) {
                String id = rs.getString("id");
                String digits = id.replaceAll("\\D", "");
                if (!digits.isEmpty()) {
                    maxNum = Math.max(maxNum, Integer.parseInt(digits));
                }
            }
            return prefix + (maxNum + 1);
        } catch (SQLException e) {
            return prefix + "1";
        }
    }

    @GetMapping("/doctors")
    public List<Map<String, Object>> getDoctors() throws SQLException {
        List<Map<String, Object>> list = new ArrayList<>();
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM doctors")) {
            while (rs.next()) {
                Map<String, Object> row = new HashMap<>();
                row.put("id", rs.getString("id"));
                row.put("name", rs.getString("name"));
                row.put("specialization", rs.getString("specialization"));
                row.put("workStart", rs.getString("workStart"));
                row.put("workEnd", rs.getString("workEnd"));
                list.add(row);
            }
        }
        return list;
    }

    @PostMapping("/doctors")
    public ResponseEntity<?> createDoctor(@RequestBody Map<String, String> body) throws SQLException {
        String name = body.getOrDefault("name", "").trim();
        String specialization = body.getOrDefault("specialization", "").trim();
        String workStart = body.getOrDefault("workStart", "09:00");
        String workEnd = body.getOrDefault("workEnd", "17:00");

        if (name.isEmpty() || specialization.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Name and Specialization are required."));
        }
        if (!TIME_RE.matcher(workStart).matches() || !TIME_RE.matcher(workEnd).matches()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Working hours must be HH:MM."));
        }

        String id = generateNextId("doctors", "D");
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("INSERT INTO doctors VALUES(?,?,?,?,?)")) {
            ps.setString(1, id);
            ps.setString(2, name);
            ps.setString(3, specialization);
            ps.setString(4, workStart);
            ps.setString(5, workEnd);
            ps.executeUpdate();
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "id", id, "name", name, "specialization", specialization, "workStart", workStart, "workEnd", workEnd));
    }

    @DeleteMapping("/doctors/{id}")
    public ResponseEntity<?> deleteDoctor(@PathVariable String id) throws SQLException {
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM doctors WHERE id = ?")) {
            ps.setString(1, id);
            if (ps.executeUpdate() == 0) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Doctor not found."));
            }
        }
        return ResponseEntity.ok(Map.of("success", true));
    }

    @GetMapping("/doctors/{id}/slots")
    public ResponseEntity<?> getDoctorSlots(@PathVariable String id, @RequestParam String date) throws SQLException {
        if (!DATE_RE.matcher(date).matches()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid date format."));
        }
        try (Connection conn = getConnection();
             PreparedStatement psDoc = conn.prepareStatement("SELECT * FROM doctors WHERE id = ?");
             PreparedStatement psAppt = conn.prepareStatement("SELECT time FROM appointments WHERE doctorId = ? AND date = ? AND status = 'booked'")) {
            psDoc.setString(1, id);
            ResultSet rsDoc = psDoc.executeQuery();
            if (!rsDoc.next()) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Doctor not found."));

            String workStart = rsDoc.getString("workStart");
            String workEnd = rsDoc.getString("workEnd");

            psAppt.setString(1, id);
            psAppt.setString(2, date);
            ResultSet rsAppt = psAppt.executeQuery();
            Set<String> bookedSlots = new HashSet<>();
            while (rsAppt.next()) bookedSlots.add(rsAppt.getString("time"));

            String[] startParts = workStart.split(":");
            String[] endParts = workEnd.split(":");
            int curr = Integer.parseInt(startParts[0]) * 60 + Integer.parseInt(startParts[1]);
            int end = Integer.parseInt(endParts[0]) * 60 + Integer.parseInt(endParts[1]);

            List<String> availableSlots = new ArrayList<>();
            while (curr < end) {
                String timeStr = String.format("%02d:%02d", curr / 60, curr % 60);
                if (!bookedSlots.contains(timeStr)) availableSlots.add(timeStr);
                curr += 30;
            }
            return ResponseEntity.ok(availableSlots);
        }
    }

    @GetMapping("/patients")
    public List<Map<String, Object>> getPatients() throws SQLException {
        List<Map<String, Object>> list = new ArrayList<>();
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM patients")) {
            while (rs.next()) {
                Map<String, Object> row = new HashMap<>();
                row.put("id", rs.getString("id"));
                row.put("name", rs.getString("name"));
                row.put("age", rs.getInt("age"));
                row.put("phone", rs.getString("phone"));
                row.put("address", rs.getString("address"));
                row.put("problem", rs.getString("problem"));
                list.add(row);
            }
        }
        return list;
    }

    @PostMapping("/patients")
    public ResponseEntity<?> createPatient(@RequestBody Map<String, Object> body) throws SQLException {
        String name = ((String) body.getOrDefault("name", "")).trim();
        String rawAge = String.valueOf(body.get("age"));
        String phone = String.valueOf(body.getOrDefault("phone", ""));
        String address = ((String) body.getOrDefault("address", "")).trim();
        String problem = ((String) body.getOrDefault("problem", "")).trim();

        String cleanPhone = phone.replaceAll("\\D", "");
        int age;
        try { age = Integer.parseInt(rawAge); } catch (NumberFormatException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "Age must be a valid number."));
        }

        if (name.isEmpty() || address.isEmpty() || problem.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Required fields cannot be empty."));
        }
        if (age <= 0 || age > 130) return ResponseEntity.badRequest().body(Map.of("error", "Provide a realistic patient age."));
        if (!INDIA_PHONE_RE.matcher(cleanPhone).matches()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid Indian mobile number."));
        }

        String id = generateNextId("patients", "P");
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("INSERT INTO patients VALUES(?,?,?,?,?,?)")) {
            ps.setString(1, id);
            ps.setString(2, name);
            ps.setInt(3, age);
            ps.setString(4, cleanPhone);
            ps.setString(5, address);
            ps.setString(6, problem);
            ps.executeUpdate();
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "id", id, "name", name, "age", age, "phone", cleanPhone, "address", address, "problem", problem));
    }

    @DeleteMapping("/patients/{id}")
    public ResponseEntity<?> deletePatient(@PathVariable String id) throws SQLException {
        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM patients WHERE id = ?")) {
            ps.setString(1, id);
            if (ps.executeUpdate() == 0) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Patient not found."));
            }
        }
        return ResponseEntity.ok(Map.of("success", true));
    }

    @GetMapping("/appointments")
    public List<Map<String, Object>> getAppointments(@RequestParam(required = false) String date) throws SQLException {
        List<Map<String, Object>> list = new ArrayList<>();
        String sql = "SELECT * FROM appointments";
        if (date != null) sql += " WHERE date = ?";
        sql += " ORDER BY date ASC, time ASC";

        try (Connection conn = getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            if (date != null) ps.setString(1, date);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new HashMap<>();
                    row.put("id", rs.getString("id"));
                    row.put("doctorId", rs.getString("doctorId"));
                    row.put("patientId", rs.getString("patientId"));
                    row.put("doctorName", rs.getString("doctorName"));
                    row.put("patientName", rs.getString("patientName"));
                    row.put("date", rs.getString("date"));
                    row.put("time", rs.getString("time"));
                    row.put("reason", rs.getString("reason"));
                    row.put("status", rs.getString("status"));
                    row.put("createdAt", rs.getString("createdAt"));
                    list.add(row);
                }
            }
        }
        return list;
    }

    @PostMapping("/appointments")
    public ResponseEntity<?> bookAppointment(@RequestBody Map<String, String> body) throws SQLException {
        String docId = body.get("doctorId");
        String patId = body.get("patientId");
        String date = body.get("date");
        String timeStr = body.get("time");
        String reason = body.getOrDefault("reason", "");

        if (!DATE_RE.matcher(date).matches() || !TIME_RE.matcher(timeStr).matches()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid date/time notation."));
        }

        try (Connection conn = getConnection();
             PreparedStatement psDoc = conn.prepareStatement("SELECT * FROM doctors WHERE id = ?");
             PreparedStatement psPat = conn.prepareStatement("SELECT * FROM patients WHERE id = ?");
             PreparedStatement psCheck = conn.prepareStatement("SELECT 1 FROM appointments WHERE doctorId = ? AND date = ? AND time = ? AND status = 'booked'")) {

            psDoc.setString(1, docId);
            ResultSet rsDoc = psDoc.executeQuery();
            psPat.setString(1, patId);
            ResultSet rsPat = psPat.executeQuery();

            if (!rsDoc.next() || !rsPat.next()) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Referenced Doctor or Patient not found."));
            }

            String docName = rsDoc.getString("name");
            String patName = rsPat.getString("name");

            int t = Integer.parseInt(timeStr.split(":")[0]) * 60 + Integer.parseInt(timeStr.split(":")[1]);
            int st = Integer.parseInt(rsDoc.getString("workStart").split(":")[0]) * 60 + Integer.parseInt(rsDoc.getString("workStart").split(":")[1]);
            int et = Integer.parseInt(rsDoc.getString("workEnd").split(":")[0]) * 60 + Integer.parseInt(rsDoc.getString("workEnd").split(":")[1]);
            if (t < st || t >= et) return ResponseEntity.badRequest().body(Map.of("error", "Doctor unavailable at this hour."));

            psCheck.setString(1, docId);
            psCheck.setString(2, date);
            psCheck.setString(3, timeStr);
            if (psCheck.executeQuery().next()) return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "Slot has already been taken."));

            String apptId = generateNextId("appointments", "A");
            try (PreparedStatement psIns = conn.prepareStatement("INSERT INTO appointments VALUES(?,?,?,?,?,?,?,?,?,?)")) {
                psIns.setString(1, apptId);
                psIns.setString(2, docId);
                psIns.setString(3, patId);
                psIns.setString(4, docName);
                psIns.setString(5, patName);
                psIns.setString(6, date);
                psIns.setString(7, timeStr);
                psIns.setString(8, reason);
                psIns.setString(9, "booked");
                psIns.setString(10, Instant.now().toString());
                psIns.executeUpdate();
            }
            return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", apptId, "doctorId", docId, "patientId", patId, "date", date, "time", timeStr, "status", "booked"));
        }
    }

    @PatchMapping("/appointments/{id}/cancel")
    public ResponseEntity<?> cancelAppointment(@PathVariable String id) throws SQLException {
        try (Connection conn = getConnection();
             PreparedStatement psUpd = conn.prepareStatement("UPDATE appointments SET status = 'cancelled' WHERE id = ? AND status = 'booked'")) {
            psUpd.setString(1, id);
            if (psUpd.executeUpdate() == 0) {
                return ResponseEntity.badRequest().body(Map.of("error", "Appointment already inactive or missing."));
            }
            try (PreparedStatement psSel = conn.prepareStatement("SELECT * FROM appointments WHERE id = ?")) {
                psSel.setString(1, id);
                ResultSet rs = psSel.executeQuery();
                rs.next();
                return ResponseEntity.ok(Map.of("id", id, "status", "cancelled", "date", rs.getString("date"), "time", rs.getString("time")));
            }
        }
    }

    @PatchMapping("/appointments/{id}/reschedule")
    public ResponseEntity<?> rescheduleAppointment(@PathVariable String id, @RequestBody Map<String, String> body) throws SQLException {
        String newDate = body.get("date");
        String newTime = body.get("time");
        if (newDate == null || newTime == null || !DATE_RE.matcher(newDate).matches() || !TIME_RE.matcher(newTime).matches()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Valid rescheduling target parameters required."));
        }

        try (Connection conn = getConnection();
             PreparedStatement psSel = conn.prepareStatement("SELECT * FROM appointments WHERE id = ?")) {
            psSel.setString(1, id);
            ResultSet rs = psSel.executeQuery();
            if (!rs.next() || !"booked".equals(rs.getString("status"))) {
                return ResponseEntity.badRequest().body(Map.of("error", "Active appointment record missing."));
            }

            String docId = rs.getString("doctorId");
            try (PreparedStatement psCheck = conn.prepareStatement("SELECT 1 FROM appointments WHERE doctorId = ? AND date = ? AND time = ? AND status = 'booked' AND id != ?")) {
                psCheck.setString(1, docId);
                psCheck.setString(2, newDate);
                psCheck.setString(3, newTime);
                psCheck.setString(4, id);
                if (psCheck.executeQuery().next()) return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "Target slot is occupied."));
            }

            try (PreparedStatement psUpd = conn.prepareStatement("UPDATE appointments SET date = ?, time = ? WHERE id = ?")) {
                psUpd.setString(1, newDate);
                psUpd.setString(2, newTime);
                psUpd.setString(3, id);
                psUpd.executeUpdate();
            }
            return ResponseEntity.ok(Map.of("id", id, "date", newDate, "time", newTime, "status", "booked"));
        }
    }

    @PostMapping("/appointments/reports/daily")
    public ResponseEntity<?> generateReport(@RequestBody Map<String, String> body) throws SQLException, IOException {
        String date = body.getOrDefault("date", "");
        if (!DATE_RE.matcher(date).matches()) return ResponseEntity.badRequest().body(Map.of("error", "Valid summary ledger date tracking needed."));

        List<Map<String, Object>> appts = getAppointments(date);
        int booked = 0;
        for (Map<String, Object> a : appts) {
            if ("booked".equals(a.get("status"))) booked++;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("============================================================\n");
        sb.append("HOSPITAL APPOINTMENT SYSTEM - CLINICAL DATABASE SUMMARY\n");
        sb.append("Date: ").append(date).append("\n");
        sb.append("============================================================\n\n");
        sb.append(String.format("Total entries: %d  (Active: %d, Cancelled: %d)\n", appts.size(), booked, appts.size() - booked));
        sb.append("-".repeat(60)).append("\n");
        sb.append(String.format("%-8s %-12s %-20s %-20s\n", "TIME", "STATUS", "DOCTOR", "PATIENT"));
        sb.append("-".repeat(60)).append("\n");

        for (Map<String, Object> a : appts) {
            sb.append(String.format("%-8s %-12s %-20s %-20s\n",
                    a.get("time"), a.get("status"), a.get("doctorName"), a.get("patientName")));
        }
        sb.append("\n").append("=".repeat(60));

        String content = sb.toString();
        String fileName = "summary-" + date + ".txt";
        java.nio.file.Path filePath = Paths.get(REPORTS_DIR, fileName);
        Files.writeString(filePath, content);

        return ResponseEntity.ok(Map.of("filePath", filePath.toAbsolutePath().toString(), "content", content));
    }

    @GetMapping("/appointments/reports/list")
    public List<String> listReports() {
        String[] files = new File(REPORTS_DIR).list((dir, name) -> name.endsWith(".txt"));
        return files != null ? Arrays.asList(files) : Collections.emptyList();
    }

    @GetMapping(value = "/appointments/reports/{filename}", produces = "text/plain")
    public ResponseEntity<String> getReport(@PathVariable String filename) throws IOException {
        java.nio.file.Path p = Paths.get(REPORTS_DIR, filename);
        if (!Files.exists(p)) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(null);
        return ResponseEntity.ok(Files.readString(p));
    }

    @GetMapping("/health")
    public Map<String, String> health() { return Map.of("status", "ok"); }
}