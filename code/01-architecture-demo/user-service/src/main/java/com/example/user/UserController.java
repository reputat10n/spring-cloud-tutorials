package com.example.user;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户查询接口。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@RestController
@RequestMapping("/users")
public class UserController {

    private static final Logger log = LoggerFactory.getLogger(UserController.class);

    private static final Map<Long, String> USERS = Map.of(
            1L, "张三",
            2L, "李四"
    );

    private final int serverPort;

    public UserController(@Value("${server.port}") int serverPort) {
        this.serverPort = serverPort;
    }

    @GetMapping("/{id}")
    public UserResponse getUser(@PathVariable Long id) {
        log.info("查询用户: id={}", id);
        String name = USERS.get(id);
        if (name == null) {
            throw new IllegalArgumentException("用户不存在: " + id);
        }
        return new UserResponse(id, name, serverPort);
    }

    /**
     * 用户响应。
     *
     * @param id 用户编号
     * @param name 用户姓名
     * @param instancePort 当前提供响应的服务实例端口
     * @author zhouzj
     * @since 2026-12-09
     * @version 1.0
     */
    public record UserResponse(Long id, String name, int instancePort) {
    }
}