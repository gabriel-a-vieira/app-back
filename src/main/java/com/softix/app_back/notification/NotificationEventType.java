package com.softix.app_back.notification;

public enum NotificationEventType {

    APPOINTMENT_CREATED,
    APPOINTMENT_CANCELLED,
    APPOINTMENT_RESCHEDULED,

    /** The appointment still stands, but left this professional's schedule. Never sent to the client. */
    APPOINTMENT_REASSIGNED

}
