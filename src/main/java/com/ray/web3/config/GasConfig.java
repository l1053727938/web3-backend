package com.ray.web3.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Gas 水位 / EIP-1559 配置装配（第 6 周 Day 1-2）
 */
@Configuration
@EnableConfigurationProperties(GasProperties.class)
public class GasConfig {
}