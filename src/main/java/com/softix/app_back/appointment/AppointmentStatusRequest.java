package com.softix.app_back.appointment;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

public record AppointmentStatusRequest(
        @NotEmpty(message = "Nenhum agendamento informado") List<String> ids,
        @NotNull(message = "Status é obrigatório") AppointmentStatus status) {
}
