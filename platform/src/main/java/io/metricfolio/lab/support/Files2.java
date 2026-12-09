package io.metricfolio.lab.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** 파일 트리 복사·해시·경로 처리 도우미. */
public final class Files2 {

    /** 수집 스냅샷에서 제외하는 빌드 산출물·의존성 디렉터리. */
    /** 어느 깊이에 있어도 제외하는 디렉터리. */
    public static final Set<String> ALWAYS_EXCLUDED = Set.of(".git", "node_modules");
    /** 프로젝트 루트나 frontend/ 바로 아래에 있을 때만 빌드 산출물로 보고 제외한다(src/build 같은 소스 폴더는 보존). */
    public static final Set<String> BUILD_DIRS = Set.of("target", "dist", "build", "coverage", ".gradle", ".idea", ".vite");

    private Files2() {
    }

    public static void copyTree(Path source, Path target, Predicate<Path> include) {
        try {
            Files.createDirectories(target);
            Files.walkFileTree(source, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    Path rel = source.relativize(dir);
                    if (!rel.toString().isEmpty() && !include.test(rel)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    Files.createDirectories(target.resolve(rel.toString()));
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Path rel = source.relativize(file);
                    if (include.test(rel) && attrs.isRegularFile()) {
                        Files.copy(file, target.resolve(rel.toString()), StandardCopyOption.REPLACE_EXISTING);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 빌드 산출물 디렉터리를 제외하는 기본 필터. */
    public static boolean notBuildOutput(Path relative) {
        int i = 0;
        for (Path part : relative) {
            String name = part.toString();
            if (ALWAYS_EXCLUDED.contains(name)) {
                return false;
            }
            boolean buildRoot = i == 0 || (i == 1 && "frontend".equals(relative.getName(0).toString()));
            if (buildRoot && BUILD_DIRS.contains(name) && relative.getNameCount() > i + 1) {
                return false;
            }
            i++;
        }
        return true;
    }

    public static List<Path> listFiles(Path root) {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> s = Files.walk(root)) {
            return s.filter(Files::isRegularFile).map(root::relativize).sorted(Comparator.comparing(p -> p.toString().replace('\\', '/'))).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String sha256(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 디렉터리 내용 전체(상대 경로 + 내용)의 해시. */
    public static String treeHash(Path root) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (Path rel : listFiles(root)) {
                md.update(rel.toString().replace('\\', '/').getBytes());
                md.update(sha256(root.resolve(rel)).getBytes());
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void deleteTree(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> s = Files.walk(root)) {
            List<Path> all = new ArrayList<>(s.toList());
            all.sort(Comparator.reverseOrder());
            for (Path p : all) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 로그 cwd 대조용 경로 정규화: 구분자 통일, 대소문자 무시, 끝 구분자 제거. */
    public static String normalizePath(String path) {
        if (path == null) {
            return "";
        }
        String p = path.trim().replace('\\', '/');
        while (p.endsWith("/") && p.length() > 1) {
            p = p.substring(0, p.length() - 1);
        }
        return p.toLowerCase(Locale.ROOT);
    }

    /** 루트 밖으로 벗어나지 않는 하위 경로를 해석한다. */
    public static Path safeResolve(Path root, String relative) {
        Path resolved = root.resolve(relative == null ? "" : relative).normalize();
        if (!resolved.startsWith(root.normalize())) {
            throw new IllegalArgumentException("잘못된 경로");
        }
        return resolved;
    }

    public static String readString(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void writeString(Path file, String content) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
