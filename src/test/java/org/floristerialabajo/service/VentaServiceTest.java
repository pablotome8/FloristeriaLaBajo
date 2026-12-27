package org.floristerialabajo.service;

import org.floristerialabajo.model.FlorCompra;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.sql.Date;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class VentaServiceTest {
    private static final Date FECHA = Date.valueOf("2026-03-01");
    private final VentaService servicio = new VentaService(() -> fail("No debe abrir una conexión"));

    static Stream<Arguments> cabecerasInvalidas() {
        return Stream.of(
                arguments(0, 1, "tarjeta", FECHA),
                arguments(1, -1, "tarjeta", FECHA),
                arguments(1, 1, null, FECHA),
                arguments(1, 1, "  ", FECHA),
                arguments(1, 1, "otro", FECHA),
                arguments(1, 1, "efectivo", null));
    }

    @ParameterizedTest
    @MethodSource("cabecerasInvalidas")
    void rechazaCabecera(int trabajador, int cliente, String pago, Date fecha) {
        assertEquals(-1, servicio.registrarVenta(trabajador, cliente, pago, fecha,
                List.of(new FlorCompra(0, 1, 1))));
    }

    @Test
    void rechazaVentaSinLineas() {
        rechazar(null);
        rechazar(List.of());
        rechazar(Collections.singletonList(null));
    }

    @Test
    void rechazaFlorOCantidadInvalida() {
        rechazar(List.of(new FlorCompra(0, 0, 1)));
        rechazar(List.of(new FlorCompra(0, 1, 0)));
        rechazar(List.of(new FlorCompra(0, 1, -1)));
    }

    @Test
    void rechazaDesbordamientoAlAgrupar() {
        rechazar(List.of(new FlorCompra(0, 1, Integer.MAX_VALUE), new FlorCompra(0, 1, 1)));
    }

    private void rechazar(List<FlorCompra> lineas) {
        assertEquals(-1, servicio.registrarVenta(1, 1, "efectivo", FECHA, lineas));
    }
}
