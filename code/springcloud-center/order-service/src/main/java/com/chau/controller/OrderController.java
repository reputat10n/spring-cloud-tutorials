package com.chau.controller;

import com.chau.client.UserClient;
import com.chau.dto.OrderResponse;
import com.chau.dto.UserResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * @author zhouzj
 * @version 1.0
 * @since 2026/12/10
 */

@RestController
@RequestMapping("/orders")
public class OrderController {

    private static final Logger log = LoggerFactory.getLogger(OrderController.class);

    private final UserClient userClient;

    public OrderController(UserClient userClient) {
        this.userClient = userClient;
    }

    @GetMapping("/{orderId}")
    public OrderResponse getOrder(@PathVariable Long orderId) {
        UserResponse user = userClient.getUser(1L);
        log.info("Fetched user information, orderId={}, userId={}, instancePort={}",
                orderId, user.id(), user.instancePort());

        return new OrderResponse(orderId, user);
    }
}