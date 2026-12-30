package io.github.okaidev.pickupcode;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 静态作用域元数据校验（2026-12-31）：
 *  - module.prop 必须声明 API 102 + staticScope=true；
 *  - scope.list 必须与 XposedTargets.packages()（代码实际注入目标）+ system 完全一致；
 *  - 防止以后新增可选应用只改代码或只改清单，导致静态作用域下静默失效。
 */
public class ScopeListTest {

    private static String read(String name) throws Exception {
        ClassLoader cl = ScopeListTest.class.getClassLoader();
        InputStream in = cl.getResourceAsStream("META-INF/xposed/" + name);
        if (in == null) {
            for (String base : new String[]{"resources", "app/resources"}) {
                File f = new File(base, "META-INF/xposed/" + name);
                if (f.isFile()) {
                    in = new FileInputStream(f);
                    break;
                }
            }
        }
        assertNotNull("缺少 META-INF/xposed/" + name, in);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    private static Set<String> scopeList() throws Exception {
        Set<String> out = new LinkedHashSet<>();
        for (String line : read("scope.list").split("\\r?\\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            assertTrue("scope.list 重复项: " + s, out.add(s));
        }
        return out;
    }

    @Test public void modulePropDeclaresApi102AndStaticScope() throws Exception {
        Properties p = new Properties();
        p.load(new StringReader(read("module.prop")));
        assertEquals("102", p.getProperty("minApiVersion"));
        assertEquals("102", p.getProperty("targetApiVersion"));
        assertEquals("true", p.getProperty("staticScope"));
        assertEquals("protective", p.getProperty("exceptionMode"));
    }

    @Test public void scopeListMatchesInjectedTargets() throws Exception {
        Set<String> expected = new LinkedHashSet<>(XposedTargets.packages());
        expected.add("system");
        Set<String> actual = scopeList();
        assertEquals("scope.list 必须与 XposedTargets.packages() + system 一致", expected, actual);
        assertTrue(actual.contains("system"));
        assertFalse("现代 API 用 system 表示 system_server，不能写 android",
                actual.contains("android"));
        // 与代码常量防漂移：这些是 XposedEntry 分支实际使用的包名常量（编译期内联）。
        Set<String> p = XposedTargets.packages();
        assertTrue(p.contains(Honor.PKG_MMS));
        assertTrue(p.contains(NotesBackend.PKG_XIAOMI));
        assertTrue(p.contains(AppParcelData.CAINIAO));
        assertTrue(p.contains(AppParcelData.PINDUODUO));
        assertTrue(p.contains(RearHostHook.HOST));
        assertTrue(p.contains(Flyme.PKG_MMS));
        assertTrue(p.contains(Flyme.PKG_MMS_ALT));
        assertTrue(p.contains(Flyme.PKG_PHONE));
        assertTrue(p.contains(Flyme.PKG_LAUNCHER));
    }
}
