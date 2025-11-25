/*
OnlineFitnessPlatform.java

Single-file runnable Java backend skeleton for an Online Fitness Training Platform.
- No external dependencies (uses com.sun.net.httpserver included in JDK)
- In-memory storage (ConcurrentHashMap)
- JSON is handled with very small helper methods (not a full JSON library)

Features included:
- Models: User, WorkoutPlan, NutritionPlan, TrainingSession, ProgressEntry
- Repositories: in-memory maps
- Services: user registration, login (simple token), CRUD for plans/sessions/progress
- HTTP endpoints (basic REST-like):
    POST   /users/register     {"name":"","email":"","password":""}
    POST   /users/login        {"email":"","password":""} -> returns token
    GET    /users/{id}
    POST   /workouts          (auth header: X-Auth-Token) {"title":"","exercises":[...]}
    GET    /workouts
    POST   /sessions          (auth) {"workoutId":...,"datetime":"2025-11-25T18:00"}
    GET    /progress/{userId}
    POST   /progress          (auth) {"userId":...,"notes":"","weight":72.5}

How to run:
1) javac OnlineFitnessPlatform.java
2) java OnlineFitnessPlatform

Then use curl or Postman to hit endpoints on http://localhost:8000

Notes & limitations:
- This is a starting skeleton for educational/demo use. Not production-ready.
- Passwords are stored in plain text (for demo). Replace with hashing for real apps.
- Auth is a very simple token map. Replace with JWT or OAuth in real projects.
- JSON parsing implemented by naive helpers; use Jackson/Gson in real projects.
*/

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpExchange;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

public class OnlineFitnessPlatform {

    /* ---------- Models ---------- */
    static class User {
        final UUID id = UUID.randomUUID();
        String name;
        String email;
        String password; // demo only

        User(String name, String email, String password) {
            this.name = name; this.email = email; this.password = password;
        }
    }

    static class WorkoutPlan {
        final UUID id = UUID.randomUUID();
        UUID ownerId;
        String title;
        List<String> exercises = new ArrayList<>();

        WorkoutPlan(UUID ownerId, String title, List<String> exercises) {
            this.ownerId = ownerId; this.title = title; this.exercises.addAll(exercises);
        }
    }

    static class NutritionPlan {
        final UUID id = UUID.randomUUID();
        UUID ownerId;
        String description;

        NutritionPlan(UUID ownerId, String description) {
            this.ownerId = ownerId; this.description = description;
        }
    }

    static class TrainingSession {
        final UUID id = UUID.randomUUID();
        UUID workoutId;
        LocalDateTime dateTime;
        boolean live;

        TrainingSession(UUID workoutId, LocalDateTime dateTime, boolean live) {
            this.workoutId = workoutId; this.dateTime = dateTime; this.live = live;
        }
    }

    static class ProgressEntry {
        final UUID id = UUID.randomUUID();
        UUID userId;
        LocalDateTime timestamp = LocalDateTime.now();
        Double weight; // kg
        String notes;

        ProgressEntry(UUID userId, Double weight, String notes) {
            this.userId = userId; this.weight = weight; this.notes = notes;
        }
    }

    /* ---------- In-memory repositories ---------- */
    static final Map<UUID, User> users = new ConcurrentHashMap<>();
    static final Map<UUID, WorkoutPlan> workouts = new ConcurrentHashMap<>();
    static final Map<UUID, NutritionPlan> nutritionPlans = new ConcurrentHashMap<>();
    static final Map<UUID, TrainingSession> sessions = new ConcurrentHashMap<>();
    static final Map<UUID, List<ProgressEntry>> progress = new ConcurrentHashMap<>();

    // Very simple auth: token -> userId
    static final Map<String, UUID> authTokens = new ConcurrentHashMap<>();

    /* ---------- HTTP helpers ---------- */
    static void sendJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    static String readBody(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .lines().collect(Collectors.joining("\n"));
        }
    }

    // naive json helpers (for demo only)
    static Map<String, Object> parseJsonObject(String s) {
        // This is intentionally simple: supports flat objects with string/number/array values.
        Map<String, Object> map = new HashMap<>();
        s = s.trim();
        if (!s.startsWith("{")) return map;
        s = s.substring(1, s.lastIndexOf('}'));
        // split on top-level commas
        List<String> parts = splitTopLevel(s, ',');
        for (String part : parts) {
            int colon = part.indexOf(':');
            if (colon < 0) continue;
            String key = trimQuotes(part.substring(0, colon).trim());
            String val = part.substring(colon + 1).trim();
            if (val.startsWith("\"")) map.put(key, trimQuotes(val));
            else if (val.startsWith("[")) {
                String inner = val.substring(1, val.lastIndexOf(']'));
                List<String> items = splitTopLevel(inner, ',').stream().map(String::trim).map(OnlineFitnessPlatform::trimQuotes).collect(Collectors.toList());
                map.put(key, items);
            } else if (val.equals("null")) map.put(key, null);
            else if (val.equals("true") || val.equals("false")) map.put(key, Boolean.valueOf(val));
            else {
                try { map.put(key, Double.valueOf(val)); } catch (Exception e) { map.put(key, val); }
            }
        }
        return map;
    }

    static List<String> splitTopLevel(String s, char sep) {
        List<String> out = new ArrayList<>();
        int depth = 0; StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); ++i) {
            char c = s.charAt(i);
            if (c == '{' || c == '[') depth++;
            if (c == '}' || c == ']') depth--;
            if (c == sep && depth == 0) { out.add(cur.toString()); cur.setLength(0); }
            else cur.append(c);
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out.stream().map(String::trim).filter(x->!x.isEmpty()).collect(Collectors.toList());
    }

    static String trimQuotes(String s) {
        s = s.trim(); if (s.startsWith("\"") && s.endsWith("\"")) return s.substring(1, s.length()-1);
        return s;
    }

    static String toJson(Object obj) {
        if (obj == null) return "null";
        if (obj instanceof String) return "\"" + escape((String) obj) + "\"";
        if (obj instanceof Number || obj instanceof Boolean) return obj.toString();
        if (obj instanceof Map) {
            Map<?,?> m = (Map<?,?>) obj;
            return "{" + m.entrySet().stream().map(e -> toJson(String.valueOf(e.getKey())) + ":" + toJson(e.getValue())).collect(Collectors.joining(",")) + "}";
        }
        if (obj instanceof Collection) {
            Collection<?> c = (Collection<?>) obj;
            return "[" + c.stream().map(OnlineFitnessPlatform::toJson).collect(Collectors.joining(",")) + "]";
        }
        // fallback: serialize fields
        StringBuilder sb = new StringBuilder(); sb.append("{");
        boolean first = true;
        for (java.lang.reflect.Field f : obj.getClass().getDeclaredFields()) {
            if (!first) sb.append(","); first = false;
            try { f.setAccessible(true); sb.append(toJson(f.getName())).append(":").append(toJson(f.get(obj))); } catch (Exception e) {}
        }
        sb.append("}"); return sb.toString();
    }

    static String escape(String s) { return s.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n"); }

    /* ---------- Handlers ---------- */
    static class RegisterHandler implements HttpHandler {
        public void handle(HttpExchange ex) throws IOException {
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) { ex.sendResponseHeaders(405, -1); return; }
            String body = readBody(ex);
            Map<String, Object> map = parseJsonObject(body);
            String name = (String) map.getOrDefault("name", "");
            String email = (String) map.getOrDefault("email", "");
            String password = (String) map.getOrDefault("password", "");
            if (email.isEmpty() || password.isEmpty()) { sendJson(ex,400, toJson(Map.of("error","email and password required"))); return; }
            // check existing
            boolean exists = users.values().stream().anyMatch(u -> u.email.equalsIgnoreCase(email));
            if (exists) { sendJson(ex,409, toJson(Map.of("error","email already registered"))); return; }
            User u = new User(name, email, password);
            users.put(u.id, u);
            sendJson(ex,201, toJson(Map.of("id", u.id.toString(), "email", u.email, "name", u.name)));
        }
    }

    static class LoginHandler implements HttpHandler {
        public void handle(HttpExchange ex) throws IOException {
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) { ex.sendResponseHeaders(405, -1); return; }
            String body = readBody(ex);
            Map<String, Object> map = parseJsonObject(body);
            String email = (String) map.getOrDefault("email", "");
            String password = (String) map.getOrDefault("password", "");
            Optional<User> ou = users.values().stream().filter(u->u.email.equalsIgnoreCase(email)&&u.password.equals(password)).findFirst();
            if (ou.isEmpty()) { sendJson(ex,401, toJson(Map.of("error","invalid credentials"))); return; }
            User u = ou.get();
            String token = UUID.randomUUID().toString();
            authTokens.put(token, u.id);
            sendJson(ex,200, toJson(Map.of("token", token, "userId", u.id.toString())));
        }
    }

    static UUID requireAuth(HttpExchange ex) throws IOException {
        String token = ex.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null) return null;
        return authTokens.get(token);
    }

    static class WorkoutCreateHandler implements HttpHandler {
        public void handle(HttpExchange ex) throws IOException {
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) { ex.sendResponseHeaders(405, -1); return; }
            UUID uid = requireAuth(ex); if (uid==null) { sendJson(ex,401, toJson(Map.of("error","unauthorized"))); return; }
            String body = readBody(ex); Map<String,Object> m = parseJsonObject(body);
            String title = (String) m.getOrDefault("title","Untitled");
            List<String> exercises = (List<String>) m.getOrDefault("exercises", List.of());
            WorkoutPlan wp = new WorkoutPlan(uid, title, exercises);
            workouts.put(wp.id, wp);
            sendJson(ex,201, toJson(Map.of("id", wp.id.toString(), "title", wp.title)));
        }
    }

    static class WorkoutListHandler implements HttpHandler {
        public void handle(HttpExchange ex) throws IOException {
            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) { ex.sendResponseHeaders(405, -1); return; }
            List<Map<String,Object>> list = workouts.values().stream().map(w -> Map.of(
                    "id", w.id.toString(), "ownerId", w.ownerId.toString(), "title", w.title, "exercises", w.exercises
            )).collect(Collectors.toList());
            sendJson(ex,200, toJson(list));
        }
    }

    static class SessionCreateHandler implements HttpHandler {
        public void handle(HttpExchange ex) throws IOException {
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) { ex.sendResponseHeaders(405, -1); return; }
            UUID uid = requireAuth(ex); if (uid==null) { sendJson(ex,401, toJson(Map.of("error","unauthorized"))); return; }
            String body = readBody(ex); Map<String,Object> m = parseJsonObject(body);
            String wid = (String) m.getOrDefault("workoutId", "");
            String dt = (String) m.getOrDefault("datetime", LocalDateTime.now().toString());
            boolean live = Boolean.TRUE.equals(m.getOrDefault("live", Boolean.FALSE));
            UUID workoutId;
            try { workoutId = UUID.fromString(wid); } catch (Exception e) { sendJson(ex,400,toJson(Map.of("error","invalid workoutId"))); return; }
            TrainingSession ts = new TrainingSession(workoutId, LocalDateTime.parse(dt), live);
            sessions.put(ts.id, ts);
            sendJson(ex,201, toJson(Map.of("id", ts.id.toString(), "workoutId", ts.workoutId.toString(), "datetime", ts.dateTime.toString())));
        }
    }

    static class ProgressCreateHandler implements HttpHandler {
        public void handle(HttpExchange ex) throws IOException {
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) { ex.sendResponseHeaders(405, -1); return; }
            UUID uid = requireAuth(ex); if (uid==null) { sendJson(ex,401, toJson(Map.of("error","unauthorized"))); return; }
            String body = readBody(ex); Map<String,Object> m = parseJsonObject(body);
            String userIdStr = (String) m.getOrDefault("userId", "");
            Double weight = m.get("weight") instanceof Number ? ((Number)m.get("weight")).doubleValue() : null;
            String notes = (String) m.getOrDefault("notes", "");
            UUID userId;
            try { userId = UUID.fromString(userIdStr); } catch (Exception e) { sendJson(ex,400,toJson(Map.of("error","invalid userId"))); return; }
            ProgressEntry p = new ProgressEntry(userId, weight, notes);
            progress.computeIfAbsent(userId, k->new ArrayList<>()).add(p);
            sendJson(ex,201, toJson(Map.of("id", p.id.toString(), "userId", userId.toString())));
        }
    }

    static class ProgressListHandler implements HttpHandler {
        public void handle(HttpExchange ex) throws IOException {
            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) { ex.sendResponseHeaders(405, -1); return; }
            String path = ex.getRequestURI().getPath();
            String[] parts = path.split("/");
            if (parts.length < 3) { ex.sendResponseHeaders(400, -1); return; }
            String userIdStr = parts[2];
            UUID userId;
            try { userId = UUID.fromString(userIdStr); } catch (Exception e) { sendJson(ex,400,toJson(Map.of("error","invalid userId"))); return; }
            List<ProgressEntry> list = progress.getOrDefault(userId, List.of());
            List<Map<String,Object>> out = list.stream().map(p->Map.of(
                    "id", p.id.toString(), "timestamp", p.timestamp.toString(), "weight", p.weight, "notes", p.notes
            )).collect(Collectors.toList());
            sendJson(ex,200, toJson(out));
        }
    }

    /* ---------- Main: start server ---------- */
    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(8000), 0);
        server.createContext("/users/register", new RegisterHandler());
        server.createContext("/users/login", new LoginHandler());
        server.createContext("/workouts", exchange -> {
            if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) new WorkoutCreateHandler().handle(exchange);
            else if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) new WorkoutListHandler().handle(exchange);
            else exchange.sendResponseHeaders(405, -1);
        });
        server.createContext("/sessions", new SessionCreateHandler());
        server.createContext("/progress", exchange -> {
            if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) new ProgressCreateHandler().handle(exchange);
            else if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                // expecting /progress/{userId}
                new ProgressListHandler().handle(exchange);
            } else exchange.sendResponseHeaders(405, -1);
        });
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();
        System.out.println("Online Fitness Platform backend running at http://localhost:8000");
        System.out.println("Endpoints: POST /users/register, POST /users/login, POST/GET /workouts, POST /sessions, POST/GET /progress/{userId}");
    }
}
