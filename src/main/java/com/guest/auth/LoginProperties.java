package com.guest.auth;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("guest.login")
public record LoginProperties(int maxFailuresPerUser, int maxFailuresPerIp, Duration lockDuration) {}
