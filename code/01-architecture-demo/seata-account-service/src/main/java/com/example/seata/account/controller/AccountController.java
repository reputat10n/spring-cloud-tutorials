package com.example.seata.account.controller;

import com.example.seata.account.dto.AccountBalanceResponse;
import com.example.seata.account.service.AccountService;
import com.example.seata.account.tcc.AccountTccAction;
import java.math.BigDecimal;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Seata 账户 TCC 实验接口。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@RestController
@RequestMapping("/accounts")
public class AccountController {

    private final AccountService accountService;

    private final AccountTccAction accountTccAction;

    public AccountController(AccountService accountService, AccountTccAction accountTccAction) {
        this.accountService = accountService;
        this.accountTccAction = accountTccAction;
    }

    @GetMapping("/balance")
    public AccountBalanceResponse balance() {
        return accountService.getBalance();
    }

    @PostMapping("/tcc/prepare")
    public Map<String, Object> prepare(@RequestParam BigDecimal amount) {
        return Map.of("prepared", accountTccAction.prepare(amount));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleBusinessError(
            IllegalStateException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of(
                        "error", "ACCOUNT_TCC_PREPARE_FAILED",
                        "message", exception.getMessage()
                ));
    }
}