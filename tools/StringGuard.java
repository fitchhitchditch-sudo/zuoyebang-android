import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Build-time Java string & AGSL shader encryptor.
 * Usage: java StringGuard <srcDir> <targetPackage>
 */
public final class StringGuard {

    private static final int CHUNK_SIZE = 16384;

    private final Map<String, Integer> pool = new LinkedHashMap<String, Integer>();
    private final String poolCallPrefix;

    private StringGuard(String targetPkg) {
        this.poolCallPrefix = targetPkg + ".StrPool.g(";
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: StringGuard <srcDir> <targetPackage>");
            System.exit(1);
        }
        Path srcDir = Paths.get(args[0]);
        String targetPkg = args[1];

        List<Path> javaFiles = new ArrayList<Path>();
        collectJavaFiles(srcDir.toFile(), javaFiles);
        Collections.sort(javaFiles);

        StringGuard guard = new StringGuard(targetPkg);
        int fileCount = 0;
        for (Path p : javaFiles) {
            String fileName = p.getFileName().toString();
            if ("StrPool.java".equals(fileName)) {
                continue;
            }
            String src = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
            String transformed = guard.transformJava(src);
            if (!transformed.equals(src)) {
                Files.write(p, transformed.getBytes(StandardCharsets.UTF_8));
            }
            fileCount++;
        }

        int totalBytes = guard.writeStrPool(srcDir, targetPkg);
        System.out.println("StringGuard: encrypted " + guard.pool.size()
                + " unique strings (" + totalBytes + " bytes) across " + fileCount + " files");
    }

    private static void collectJavaFiles(File dir, List<Path> out) {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        for (File f : list) {
            if (f.isDirectory()) {
                collectJavaFiles(f, out);
            } else if (f.getName().endsWith(".java")) {
                out.add(f.toPath());
            }
        }
    }

    private int intern(String s) {
        if (s.contains("uniform ") && s.contains("half4 main(")) {
            s = stripGlslComments(s);
        }
        Integer existing = pool.get(s);
        if (existing != null) {
            return existing.intValue();
        }
        int id = pool.size();
        pool.put(s, Integer.valueOf(id));
        return id;
    }

    private static String stripGlslComments(String s) {
        StringBuilder out = new StringBuilder(s.length());
        String[] lines = s.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int idx = line.indexOf("//");
            if (idx >= 0) {
                line = line.substring(0, idx);
                int end = line.length();
                while (end > 0 && (line.charAt(end - 1) == ' ' || line.charAt(end - 1) == '\t')) {
                    end--;
                }
                line = line.substring(0, end);
            }
            if (idx >= 0 && line.trim().length() == 0) {
                continue;
            }
            out.append(line);
            if (i < lines.length - 1) {
                out.append('\n');
            }
        }
        return out.toString();
    }

    private String transformJava(String src) {
        int n = src.length();
        StringBuilder out = new StringBuilder(n + 256);
        int i = 0;
        while (i < n) {
            char c = src.charAt(i);

            // 1. Line comment
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                int end = src.indexOf('\n', i);
                if (end < 0) {
                    end = n;
                } else {
                    end++;
                }
                out.append(src, i, end);
                i = end;
                continue;
            }

            // 2. Block comment
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                int end = src.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
                out.append(src, i, end);
                i = end;
                continue;
            }

            // 3. Char literal
            if (c == '\'') {
                int end = skipCharLiteral(src, i);
                out.append(src, i, end);
                i = end;
                continue;
            }

            // 4. Annotation @Name(...) -> preserve compile-time constant args
            if (c == '@' && i + 1 < n && Character.isJavaIdentifierStart(src.charAt(i + 1))) {
                int j = i + 1;
                while (j < n && (Character.isJavaIdentifierPart(src.charAt(j)) || src.charAt(j) == '.')) {
                    j++;
                }
                int parenStart = skipWsAndComments(src, j);
                if (parenStart < n && src.charAt(parenStart) == '(') {
                    int end = skipBalancedParens(src, parenStart);
                    out.append(src, i, end);
                    i = end;
                    continue;
                }
            }

            // 5. String literal (+ adjacent "..." concatenation folding)
            if (c == '"') {
                ParsedStr first = parseStringLiteral(src, i);
                StringBuilder combined = new StringBuilder(first.value);
                int curEnd = first.nextIdx;
                while (true) {
                    int op = skipWsAndComments(src, curEnd);
                    if (op >= n || src.charAt(op) != '+') {
                        break;
                    }
                    if (op + 1 < n && (src.charAt(op + 1) == '+' || src.charAt(op + 1) == '=')) {
                        break;
                    }
                    int nextLit = skipWsAndComments(src, op + 1);
                    if (nextLit >= n || src.charAt(nextLit) != '"') {
                        break;
                    }
                    ParsedStr nxt = parseStringLiteral(src, nextLit);
                    int afterNext = skipWsAndComments(src, nxt.nextIdx);
                    if (afterNext < n && src.charAt(afterNext) == '.') {
                        break;
                    }
                    combined.append(nxt.value);
                    curEnd = nxt.nextIdx;
                }
                String val = combined.toString();
                if (val.isEmpty()) {
                    out.append("\"\"");
                } else {
                    int id = intern(val);
                    out.append(poolCallPrefix).append(id).append(')');
                }
                i = curEnd;
                continue;
            }

            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static int skipCharLiteral(String s, int idx) {
        int n = s.length();
        int i = idx + 1;
        while (i < n) {
            char ch = s.charAt(i);
            if (ch == '\\') {
                i += 2;
                continue;
            }
            if (ch == '\'') {
                return i + 1;
            }
            i++;
        }
        return n;
    }

    private static int skipWsAndComments(String s, int i) {
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f') {
                i++;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                int end = s.indexOf('\n', i);
                i = end < 0 ? n : end + 1;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                continue;
            }
            break;
        }
        return i;
    }

    private static int skipBalancedParens(String s, int openIdx) {
        int n = s.length();
        int depth = 0;
        int i = openIdx;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                int end = s.indexOf('\n', i);
                i = end < 0 ? n : end + 1;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                continue;
            }
            if (c == '\'') {
                i = skipCharLiteral(s, i);
                continue;
            }
            if (c == '"') {
                i = parseStringLiteral(s, i).nextIdx;
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i + 1;
                }
            }
            i++;
        }
        return n;
    }

    private static final class ParsedStr {
        final String value;
        final int nextIdx;

        ParsedStr(String value, int nextIdx) {
            this.value = value;
            this.nextIdx = nextIdx;
        }
    }

    private static ParsedStr parseStringLiteral(String s, int quoteIdx) {
        int n = s.length();
        StringBuilder sb = new StringBuilder();
        int i = quoteIdx + 1;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '"') {
                return new ParsedStr(sb.toString(), i + 1);
            }
            if (c != '\\') {
                sb.append(c);
                i++;
                continue;
            }
            i++;
            if (i >= n) {
                break;
            }
            char esc = s.charAt(i);
            switch (esc) {
                case 'b': sb.append('\b'); i++; break;
                case 't': sb.append('\t'); i++; break;
                case 'n': sb.append('\n'); i++; break;
                case 'f': sb.append('\f'); i++; break;
                case 'r': sb.append('\r'); i++; break;
                case '"': sb.append('"'); i++; break;
                case '\'': sb.append('\''); i++; break;
                case '\\': sb.append('\\'); i++; break;
                case 'u': {
                    int uEnd = i + 1;
                    while (uEnd < n && s.charAt(uEnd) == 'u') {
                        uEnd++;
                    }
                    if (uEnd + 4 <= n) {
                        int code = Integer.parseInt(s.substring(uEnd, uEnd + 4), 16);
                        sb.append((char) code);
                        i = uEnd + 4;
                    } else {
                        sb.append('u');
                        i++;
                    }
                    break;
                }
                default: {
                    if (esc >= '0' && esc <= '7') {
                        int val = esc - '0';
                        int k = i + 1;
                        if (k < n && s.charAt(k) >= '0' && s.charAt(k) <= '7') {
                            val = (val << 3) | (s.charAt(k) - '0');
                            k++;
                            if (esc <= '3' && k < n && s.charAt(k) >= '0' && s.charAt(k) <= '7') {
                                val = (val << 3) | (s.charAt(k) - '0');
                                k++;
                            }
                        }
                        sb.append((char) val);
                        i = k;
                    } else {
                        sb.append(esc);
                        i++;
                    }
                    break;
                }
            }
        }
        return new ParsedStr(sb.toString(), n);
    }

    private int writeStrPool(Path srcDir, String targetPkg) throws IOException {
        SecureRandom rng = new SecureRandom();
        long k1 = rng.nextLong() | 0x0101010101010101L;
        long k2 = rng.nextLong() | 0x0001000100010001L;
        long master = k1 ^ k2;

        ByteArrayOutputStream blob = new ByteArrayOutputStream(32768);
        StringBuilder meta = new StringBuilder(pool.size() * 5 * 6);

        int id = 0;
        for (String s : pool.keySet()) {
            byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
            int off = blob.size();
            int len = utf8.length;
            if (len > 65535) {
                throw new IllegalStateException("String exceeds 64KB limit at id=" + id);
            }
            if (off > 0xFFFFFF) {
                throw new IllegalStateException("Blob exceeds 16MB limit");
            }
            long st = master ^ ((long) id * 0x9E3779B97F4A7C15L);
            for (int k = 0; k < len; k++) {
                st ^= (st >>> 12);
                st ^= (st << 25);
                st ^= (st >>> 27);
                int kb = (int) ((st * 0x2545F4914F6CDD1DL) >>> 56) & 0xFF;
                blob.write((utf8[k] & 0xFF) ^ kb);
            }
            appendEncChar(meta, (off >>> 16) & 0xFF);
            appendEncChar(meta, (off >>> 8) & 0xFF);
            appendEncChar(meta, off & 0xFF);
            appendEncChar(meta, (len >>> 8) & 0xFF);
            appendEncChar(meta, len & 0xFF);
            id++;
        }

        byte[] data = blob.toByteArray();
        StringBuilder sb = new StringBuilder(data.length * 6 + 2048);
        sb.append("package ").append(targetPkg).append(";\n\n");
        sb.append("import java.nio.charset.StandardCharsets;\n\n");
        sb.append("public final class StrPool {\n");
        sb.append("    private static final long K1 = ").append(k1).append("L;\n");
        sb.append("    private static final long K2 = ").append(k2).append("L;\n");
        sb.append("    private static final String M = \"").append(meta).append("\";\n");
        sb.append("    private static final String[] D = {\n");
        for (int pos = 0; pos < data.length; pos += CHUNK_SIZE) {
            int end = Math.min(data.length, pos + CHUNK_SIZE);
            sb.append("        \"");
            for (int k = pos; k < end; k++) {
                appendEncChar(sb, data[k] & 0xFF);
            }
            sb.append('"');
            if (end < data.length) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("    };\n");
        sb.append("    private static final String[] C = new String[").append(pool.size()).append("];\n\n");
        sb.append("    public static String g(int id) {\n");
        sb.append("        String s = C[id];\n");
        sb.append("        return s != null ? s : u(id);\n");
        sb.append("    }\n\n");
        sb.append("    private static String u(int id) {\n");
        sb.append("        int b = id * 5;\n");
        sb.append("        String m = M;\n");
        sb.append("        int off = ((m.charAt(b) - 0x0200) << 16)\n");
        sb.append("                | ((m.charAt(b + 1) - 0x0200) << 8)\n");
        sb.append("                | (m.charAt(b + 2) - 0x0200);\n");
        sb.append("        int len = ((m.charAt(b + 3) - 0x0200) << 8)\n");
        sb.append("                | (m.charAt(b + 4) - 0x0200);\n");
        sb.append("        byte[] out = new byte[len];\n");
        sb.append("        long st = (K1 ^ K2) ^ ((long) id * 0x9E3779B97F4A7C15L);\n");
        sb.append("        for (int k = 0; k < len; k++) {\n");
        sb.append("            st ^= (st >>> 12);\n");
        sb.append("            st ^= (st << 25);\n");
        sb.append("            st ^= (st >>> 27);\n");
        sb.append("            int kb = (int) ((st * 0x2545F4914F6CDD1DL) >>> 56) & 0xFF;\n");
        sb.append("            int pos = off + k;\n");
        sb.append("            int enc = D[pos >>> 14].charAt(pos & 0x3FFF) - 0x0200;\n");
        sb.append("            out[k] = (byte) (enc ^ kb);\n");
        sb.append("        }\n");
        sb.append("        String s = new String(out, StandardCharsets.UTF_8);\n");
        sb.append("        C[id] = s;\n");
        sb.append("        return s;\n");
        sb.append("    }\n");
        sb.append("}\n");

        Path outPath = srcDir.resolve(targetPkg.replace('.', File.separatorChar)).resolve("StrPool.java");
        Files.createDirectories(outPath.getParent());
        Files.write(outPath, sb.toString().getBytes(StandardCharsets.UTF_8));
        return data.length;
    }

    private static void appendEncChar(StringBuilder sb, int b) {
        int ch = 0x0200 + (b & 0xFF);
        sb.append("\\u");
        sb.append(Character.forDigit((ch >>> 12) & 0xF, 16));
        sb.append(Character.forDigit((ch >>> 8) & 0xF, 16));
        sb.append(Character.forDigit((ch >>> 4) & 0xF, 16));
        sb.append(Character.forDigit(ch & 0xF, 16));
    }
}
