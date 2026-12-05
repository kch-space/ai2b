package com.ai2b.crypto.auth;

import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

public final class AdminPassword {
    private AdminPassword() {}

    public static void printHash() {
        var console = System.console();
        if (console == null) throw new IllegalStateException("请在交互式终端运行密码哈希生成器");
        char[] password = console.readPassword("管理员密码（至少 12 个字符）: ");
        if (password == null) return;
        try {
            CharBuffer value = CharBuffer.wrap(password);
            if (value.length() < 12 || !isSupported(value)) {
                throw new IllegalArgumentException("密码至少 12 个字符，UTF-8 长度最多 72 字节，且不能包含空字符");
            }
            console.printf("%s%n", new BCryptPasswordEncoder(12).encode(value));
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    static boolean isSupported(CharSequence password) {
        return password.length() <= 72
                && password.chars().noneMatch(value -> value == 0)
                && StandardCharsets.UTF_8.encode(CharBuffer.wrap(password)).remaining() <= 72;
    }
}
