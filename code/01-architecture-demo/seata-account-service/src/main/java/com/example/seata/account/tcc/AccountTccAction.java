package com.example.seata.account.tcc;

import java.math.BigDecimal;
import org.apache.seata.rm.tcc.api.BusinessActionContext;
import org.apache.seata.rm.tcc.api.BusinessActionContextParameter;
import org.apache.seata.rm.tcc.api.LocalTCC;
import org.apache.seata.rm.tcc.api.TwoPhaseBusinessAction;

/**
 * 账户 TCC 事务动作。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@LocalTCC
public interface AccountTccAction {

    @TwoPhaseBusinessAction(
            name = "accountTccAction",
            commitMethod = "commit",
            rollbackMethod = "rollback"
    )
    boolean prepare(@BusinessActionContextParameter(paramName = "amount") BigDecimal amount);

    boolean commit(BusinessActionContext context);

    boolean rollback(BusinessActionContext context);
}