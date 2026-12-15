import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 用 java.util.Properties 读写 Release 签名配置。
 * 写入与回读都使用字节流（store(OutputStream) / load(InputStream)），
 * 与 Gradle 侧 app/build.gradle 的 f.withInputStream { ksProps.load(it) } 完全一致：
 * 非 Latin-1 字符会被写成 \\uXXXX 转义，读回能原样还原。
 *
 * storeFile 一行单独按正斜杠原样写入，避免出现 "D\\:/..." 这种虽然等价但容易吓人的转义形式；
 * 写入前校验该值不含反斜杠、换行。
 *
 * 用法：
 *   java PropsTool.java write  <file>
 *   java PropsTool.java verify <file>
 * 取值来源：环境变量 DO_STORE_FILE / DO_STORE_PASS / DO_KEY_ALIAS / DO_KEY_PASS
 * 输出只包含 PASS/FAIL 与字符串长度，绝不打印口令本身。
 */
public class PropsTool {
    static final String[] KEYS = {"storeFile", "storePassword", "keyAlias", "keyPassword"};
    static final String[] ENVS = {"DO_STORE_FILE", "DO_STORE_PASS", "DO_KEY_ALIAS", "DO_KEY_PASS"};

    public static void main(String[] args) {
        try {
            if (args.length < 2) {
                System.out.println("用法: PropsTool.java <write|verify> <file>");
                System.exit(2);
            }
            String mode = args[0];
            String file = args[1];

            if ("write".equals(mode)) {
                String path = System.getenv("DO_STORE_FILE");
                if (path == null || path.isEmpty()) { System.out.println("FAIL 缺少 DO_STORE_FILE"); System.exit(3); }
                if (path.contains("\n") || path.contains("\r") || path.contains("\\")) {
                    System.out.println("FAIL storeFile 不能含反斜杠或换行，请使用正斜杠形式");
                    System.exit(3);
                }

                Properties p = new Properties();
                for (int i = 0; i < KEYS.length; i++) {
                    String v = System.getenv(ENVS[i]);
                    if (v == null || v.isEmpty()) { System.out.println("FAIL 缺少环境变量 " + ENVS[i]); System.exit(3); }
                    p.setProperty(KEYS[i], v);
                }

                // 先按标准规则存成字节（口令里的 \\ : = 空格 中文 都会被正确转义）
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                p.store(bos, "release signing config - generated locally, never commit this file");
                String text = bos.toString("ISO-8859-1");

                // 再把 storeFile 那一行换成原样的正斜杠路径
                StringBuilder out = new StringBuilder();
                for (String line : text.split("\n", -1)) {
                    if (line.startsWith("storeFile=")) {
                        out.append("storeFile=").append(path).append('\n');
                    } else {
                        out.append(line).append('\n');
                    }
                }

                try (OutputStream os = new FileOutputStream(file)) {
                    os.write(out.toString().getBytes(StandardCharsets.ISO_8859_1));
                }
                System.out.println("WRITE OK");
                return;
            }

            if ("verify".equals(mode)) {
                Properties q = new Properties();
                try (InputStream in = new FileInputStream(file)) {
                    q.load(in);   // 与 Gradle 相同的读取方式
                }
                boolean all = true;
                for (int i = 0; i < KEYS.length; i++) {
                    String expect = System.getenv(ENVS[i]);
                    String actual = q.getProperty(KEYS[i]);
                    boolean ok = expect != null && expect.equals(actual);
                    all &= ok;
                    System.out.println((ok ? "PASS " : "FAIL ") + KEYS[i] + " len=" + (actual == null ? -1 : actual.length()));
                }
                System.out.println(all ? "VERIFY ALL MATCH" : "VERIFY MISMATCH");
                System.exit(all ? 0 : 4);
            }

            System.out.println("mode 必须是 write 或 verify");
            System.exit(2);
        } catch (Exception e) {
            System.out.println("FAIL " + e.getClass().getSimpleName() + ": " + e.getMessage());
            System.exit(5);
        }
    }
}
