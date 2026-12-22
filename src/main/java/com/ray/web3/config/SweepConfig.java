package com.ray.web3.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 归集配置装配（第 6 周 Day 5-6）
 */
@Configuration
@EnableConfigurationProperties(SweepProperties.class)
public class SweepConfig {
}