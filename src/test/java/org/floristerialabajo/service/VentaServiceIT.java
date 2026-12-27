package org.floristerialabajo.service;

import org.floristerialabajo.model.FlorCompra;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class VentaServiceIT {
    private static final Date FECHA = Date.valueOf("2026-03-01");
    private final VentaService servicio = new VentaService(VentaServiceIT::abrir);

    private static Connection abrir() throws SQLException {
        int puerto = Integer.parseInt(System.getenv("VENTAS_IT_PORT"));
        String clave = Objects.requireNonNull(System.getenv("VENTAS_IT_PASSWORD"));
        return DriverManager.getConnection("jdbc:mysql://127.0.0.1:" + puerto
                + "/floristerialabajo?connectTimeout=5000&socketTimeout=15000", "ventas_it", clave);
    }

    @BeforeAll
    static void preparar() throws SQLException {
        try (var con = abrir(); var sql = con.createStatement()) {
            sql.executeUpdate("""
                    INSERT INTO trabajadores (dni,nombre,apellidos,fecha_baja) VALUES
                    ('T1','Alta','Prueba',NULL), ('T2','Baja','Prueba','2025-01-01')
                    """);
            sql.executeUpdate("INSERT INTO clientes (dni,nombre,apellidos) VALUES ('C1','Cliente','Prueba')");
            sql.executeUpdate("""
                    INSERT INTO flores (id_flor,nombre,precio,cantidad) VALUES
                    (1,'Rosa',2.50,5), (2,'Lirio',1.25,4), (3,'Clavel',1,3),
                    (4,'Dalia',2,5), (5,'Tulipán',1,5), (6,'Violeta',1,1)
                    """);

            // Sólo el testigo sobrevive al rollback. Las tablas de negocio usan InnoDB.
            sql.execute("CREATE TABLE testigo (stock_anterior INT, lineas INT) ENGINE=MEMORY");
            sql.execute("""
                    CREATE TRIGGER fallo_segunda_flor BEFORE UPDATE ON flores FOR EACH ROW
                    BEGIN
                        IF NEW.id_flor = 5 THEN
                            INSERT INTO testigo SELECT cantidad,
                                (SELECT COUNT(*) FROM florescompras WHERE id_flor IN (4,5))
                                FROM flores WHERE id_flor = 4;
                            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Fallo simulado en segunda flor';
                        END IF;
                    END
                    """);
        }
    }

    private static FlorCompra linea(int flor, int cantidad) {
        return new FlorCompra(0, flor, cantidad);
    }

    private int vender(FlorCompra... lineas) {
        return servicio.registrarVenta(1, 1, " TARJETA ", FECHA, List.of(lineas));
    }

    // Cada lectura comprueba lo que ve otra sesión después de cerrar la venta.
    private static int leer(String consulta, int... parametros) throws SQLException {
        try (var con = abrir(); var sql = con.prepareStatement(consulta)) {
            for (int i = 0; i < parametros.length; i++) sql.setInt(i + 1, parametros[i]);
            try (var filas = sql.executeQuery()) {
                assertTrue(filas.next(), consulta);
                int resultado = filas.getInt(1);
                assertFalse(filas.wasNull());
                assertFalse(filas.next(), consulta);
                return resultado;
            }
        }
    }

    private static int stock(int flor) throws SQLException {
        return leer("SELECT cantidad FROM flores WHERE id_flor = ?", flor);
    }

    @Test
    void confirmaImporteAgrupaLineasYAgotaStock() throws SQLException {
        int id = vender(linea(1, 2), linea(2, 1), linea(1, 3));
        assertTrue(id > 0);
        assertEquals(1, leer("""
                SELECT COUNT(*) FROM compras WHERE id_compra = ? AND importe = 13.75
                AND metodo_pago = 'tarjeta' AND fecha = '2026-03-01' AND id_trabajador = 1 AND id_cliente = 1
                """, id));
        assertEquals(2, leer("SELECT COUNT(*) FROM florescompras WHERE id_compra = ?", id));
        assertEquals(5, leer("SELECT cantidad FROM florescompras WHERE id_compra = ? AND id_flor = 1", id));
        assertEquals(1, leer("SELECT cantidad FROM florescompras WHERE id_compra = ? AND id_flor = 2", id));
        assertEquals(0, stock(1));
        assertEquals(3, stock(2));
    }

    @Test
    void rechazaStockAcumuladoInsuficiente() throws SQLException {
        int compras = leer("SELECT COUNT(*) FROM compras");
        assertEquals(-1, vender(linea(3, 2), linea(3, 2)));
        assertEquals(compras, leer("SELECT COUNT(*) FROM compras"));
        assertEquals(0, leer("SELECT COUNT(*) FROM florescompras WHERE id_flor = 3"));
        assertEquals(3, stock(3));
    }

    @Test
    void rechazaReferenciasInexistentesOTrabajadorDeBaja() throws SQLException {
        int compras = leer("SELECT COUNT(*) FROM compras");
        var cesta = List.of(linea(3, 1));
        assertEquals(-1, servicio.registrarVenta(2, 1, "tarjeta", FECHA, cesta));
        assertEquals(-1, servicio.registrarVenta(99, 1, "tarjeta", FECHA, cesta));
        assertEquals(-1, servicio.registrarVenta(1, 99, "tarjeta", FECHA, cesta));
        assertEquals(-1, vender(linea(99, 1)));
        assertEquals(compras, leer("SELECT COUNT(*) FROM compras"));
        assertEquals(3, stock(3));
    }

    @Test
    void revierteCabeceraLineasYPrimerDescuentoTrasFalloSQL() throws SQLException {
        int compras = leer("SELECT COUNT(*) FROM compras");
        assertEquals(-1, vender(linea(4, 2), linea(5, 1)));
        assertEquals(3, leer("SELECT stock_anterior FROM testigo"));
        assertEquals(2, leer("SELECT lineas FROM testigo"));
        assertEquals(compras, leer("SELECT COUNT(*) FROM compras"));
        assertEquals(0, leer("SELECT COUNT(*) FROM florescompras WHERE id_flor IN (4,5)"));
        assertEquals(5, stock(4));
        assertEquals(5, stock(5));
    }

    @Test
    void soloUnaVentaPuedeComprarLaUltimaUnidad() throws Exception {
        var inicio = new CyclicBarrier(2);
        Callable<Integer> intento = () -> {
            inicio.await(5, TimeUnit.SECONDS);
            return vender(linea(6, 1));
        };
        int compras = leer("SELECT COUNT(*) FROM compras");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(intento);
            var b = pool.submit(intento);
            var resultados = List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS));
            assertEquals(1, resultados.stream().filter(id -> id > 0).count());
            assertTrue(resultados.contains(-1));
        }
        assertEquals(compras + 1, leer("SELECT COUNT(*) FROM compras"));
        assertEquals(1, leer("SELECT COUNT(*) FROM florescompras WHERE id_flor = 6"));
        assertEquals(0, stock(6));
    }
}
