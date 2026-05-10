package com.apex.auth.aop;

import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.*;
import org.springframework.stereotype.Component;

@Aspect
@Component
@Slf4j
public class LoggingAspect {

    private static final long SLOW_THRESHOLD_MS = 500;

    @Around("(execution(* com.apex.auth.service..*(..)) || execution(* com.apex.auth.controller..*(..))) && !within(com.apex.auth.config..*)")
    public Object logAround(ProceedingJoinPoint pjp) throws Throwable {
        String method = pjp.getSignature().toShortString();
        log.debug("-> {} ", method);
        long start = System.currentTimeMillis();
        try {
            Object result = pjp.proceed();
            long elapsed = System.currentTimeMillis() - start;
            log.debug("<- {} | {}ms", method, elapsed);
            if (elapsed > SLOW_THRESHOLD_MS
                    && pjp.getSignature().getDeclaringTypeName().startsWith("com.apex.auth.service")) {
                log.warn("[PERFORMANCE] SLOW: {} took {}ms", method, elapsed);
            }
            return result;
        } catch (Exception ex) {
            log.error("X {} | {}: {}", method, ex.getClass().getSimpleName(), ex.getMessage());
            throw ex;
        }
    }

    @AfterReturning("execution(* com.apex.auth.service.AuthService.login(..))")
    public void auditLogin() {
        log.info("[SECURITY-AUDIT] Successful login");
    }

    @AfterReturning("execution(* com.apex.auth.service.AuthService.register(..))")
    public void auditRegister() {
        log.info("[SECURITY-AUDIT] New user registered");
    }
}
