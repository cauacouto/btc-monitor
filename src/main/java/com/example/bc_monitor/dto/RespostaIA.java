package com.example.bc_monitor.dto;

/** Texto gerado e quem gerou, para gravar em {@code resumo_diario}. */
public record RespostaIA(String provedor, String modelo, String texto) { }
