package com.softix.app_back.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables @Async, used by NotificationService so sending a notification
 * (network call to an external provider) never blocks the request thread
 * that created/cancelled/rescheduled the appointment. Also enables @Scheduled,
 * used by AppointmentCompletionJob.
 */
@Configuration
@EnableAsync
@EnableScheduling
public class AsyncConfig {
}
