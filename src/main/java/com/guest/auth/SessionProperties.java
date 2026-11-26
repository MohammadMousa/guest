package com.guest.auth;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("guest.session")
public record SessionProperties(Duration idleTimeout, Duration maxLifetime) {}
