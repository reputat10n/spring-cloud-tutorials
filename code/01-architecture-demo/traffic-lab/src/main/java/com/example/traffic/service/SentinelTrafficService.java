package com.example.traffic.service;

import com.alibaba.csp.sentinel.Entry;
import com.alibaba.csp.sentinel.SphU;
import com.alibaba.csp.sentinel.Tracer;
import com.alibaba.csp.sentinel.slots.block.BlockException;
import com.alibaba.csp.sentinel.slots.block.RuleConstant;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRule;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRuleManager;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRule;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRuleManager;
import com.example.traffic.exception.TrafficBlockedException;
import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Sentinel 流控与熔断实验服务。
 *
 * @author zhouzj
 * @since 2026-12-09
 * @version 1.0
 */
@Service
public class SentinelTrafficService {

    public static final String FLOW_RESOURCE = "traffic-lab-flow";

    public static final String DEGRADE_RESOURCE = "traffic-lab-degrade";

    @PostConstruct
    public void initializeRules() {
        configureFlowRule(2);
        configureDegradeRule(0.5, 10);
    }

    public String flowEntry() {
        Entry entry = null;
        try {
            entry = SphU.entry(FLOW_RESOURCE);
            return "flow-pass";
        } catch (BlockException exception) {
            throw new TrafficBlockedException(FLOW_RESOURCE, "Sentinel QPS 限流");
        } finally {
            if (entry != null) {
                entry.exit();
            }
        }
    }

    public String degradeEntry(boolean fail) {
        Entry entry = null;
        try {
            entry = SphU.entry(DEGRADE_RESOURCE);
            if (fail) {
                throw new IllegalStateException("模拟下游异常");
            }
            return "degrade-pass";
        } catch (BlockException exception) {
            throw new TrafficBlockedException(DEGRADE_RESOURCE, "Sentinel 熔断器已打开");
        } catch (RuntimeException exception) {
            Tracer.traceEntry(exception, entry);
            throw exception;
        } finally {
            if (entry != null) {
                entry.exit();
            }
        }
    }

    public BatchResult flowBatch(int count) {
        int success = 0;
        int blocked = 0;
        List<String> outcomes = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            try {
                flowEntry();
                success++;
                outcomes.add("PASS");
            } catch (TrafficBlockedException exception) {
                blocked++;
                outcomes.add("BLOCKED");
            }
        }
        return new BatchResult(count, success, blocked, outcomes);
    }

    public BatchResult degradeBatch(int failures, int successes) {
        int success = 0;
        int blocked = 0;
        int failed = 0;
        List<String> outcomes = new ArrayList<>();
        for (int i = 0; i < failures + successes; i++) {
            boolean shouldFail = i < failures;
            try {
                degradeEntry(shouldFail);
                success++;
                outcomes.add("PASS");
            } catch (TrafficBlockedException exception) {
                blocked++;
                outcomes.add("BLOCKED");
            } catch (IllegalStateException exception) {
                failed++;
                outcomes.add("FAIL");
            }
        }
        return new BatchResult(failures + successes, success, blocked, outcomes, failed);
    }

    public void configureFlowRule(double qps) {
        FlowRule rule = new FlowRule(FLOW_RESOURCE)
                .setGrade(RuleConstant.FLOW_GRADE_QPS)
                .setCount(qps)
                .setControlBehavior(RuleConstant.CONTROL_BEHAVIOR_DEFAULT);
        FlowRuleManager.loadRules(List.of(rule));
    }

    public void configureDegradeRule(double failureRatio, int timeWindowSeconds) {
        DegradeRule rule = new DegradeRule(DEGRADE_RESOURCE)
                .setGrade(RuleConstant.DEGRADE_GRADE_EXCEPTION_RATIO)
                .setCount(failureRatio)
                .setTimeWindow(timeWindowSeconds)
                .setMinRequestAmount(3)
                .setStatIntervalMs(1000);
        DegradeRuleManager.loadRules(List.of(rule));
    }

    public void resetDegradeRule() {
        DegradeRuleManager.loadRules(List.of());
        configureDegradeRule(0.5, 10);
    }

    public record BatchResult(
            int total,
            int success,
            int blocked,
            List<String> outcomes,
            int failed
    ) {

        public BatchResult(int total, int success, int blocked, List<String> outcomes) {
            this(total, success, blocked, outcomes, 0);
        }
    }
}