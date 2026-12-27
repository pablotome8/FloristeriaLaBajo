package org.floristerialabajo.service;

import org.floristerialabajo.dao.ClienteDAO;
import org.floristerialabajo.dao.CompraDAO;
import org.floristerialabajo.dao.FlorCompraDAO;
import org.floristerialabajo.dao.FlorDAO;
import org.floristerialabajo.dao.TrabajadorDAO;
import org.floristerialabajo.database.DBConnection;
import org.floristerialabajo.model.Cliente;
import org.floristerialabajo.model.Compra;
import org.floristerialabajo.model.Flor;
import org.floristerialabajo.model.FlorCompra;
import org.floristerialabajo.model.Trabajador;

import java.sql.Connection;
import java.sql.Date;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

public class VentaService {

    @FunctionalInterface
    interface Conexion {
        Connection abrir() throws SQLException;
    }

    private final Conexion conexion;

    public VentaService() {
        this(DBConnection::getConnection);
    }

    VentaService(Conexion conexion) {
        this.conexion = conexion;
    }

    private final CompraDAO compraDAO = new CompraDAO();
    private final FlorCompraDAO florCompraDAO = new FlorCompraDAO();
    private final FlorDAO florDAO = new FlorDAO();
    private final ClienteDAO clienteDAO = new ClienteDAO();
    private final TrabajadorDAO trabajadorDAO = new TrabajadorDAO();

    public int registrarVenta(int idTrabajador, int idCliente, String metodoPago, Date fecha, List<FlorCompra> detalles) {
        String metodoPagoNormalizado = metodoPago != null ? metodoPago.trim().toLowerCase(Locale.ROOT) : "";
        if (!datosCabeceraValidos(idTrabajador, idCliente, metodoPagoNormalizado, fecha)) {
            return -1;
        }

        if (detalles == null || detalles.isEmpty()) {
            System.out.println("La venta debe contener al menos una flor.");
            return -1;
        }

        // Bloquear siempre en el mismo orden, incluso si las líneas llegan invertidas.
        Map<Integer, Integer> cantidadesPorFlor = new TreeMap<>();
        for (FlorCompra detalle : detalles) {
            if (detalle == null || detalle.getIdFlor() <= 0 || detalle.getCantidad() <= 0) {
                System.out.println("La flor y la cantidad deben ser válidas.");
                return -1;
            }
            try {
                cantidadesPorFlor.merge(detalle.getIdFlor(), detalle.getCantidad(), Math::addExact);
            } catch (ArithmeticException e) {
                System.out.println("La cantidad total supera el máximo permitido.");
                return -1;
            }
        }

        Connection con = null;

        try {
            con = conexion.abrir();
            con.setAutoCommit(false);

            Trabajador trabajador = trabajadorDAO.buscarPorId(con, idTrabajador);
            if (trabajador == null) {
                System.out.println("No existe el trabajador con id: " + idTrabajador);
                con.rollback();
                return -1;
            }

            if (trabajador.getFechaBaja() != null) {
                System.out.println("El trabajador con id " + idTrabajador + " está dado de baja y no puede registrar ventas.");
                con.rollback();
                return -1;
            }

            Cliente cliente = clienteDAO.buscarPorId(con, idCliente);
            if (cliente == null) {
                System.out.println("No existe el cliente con id: " + idCliente);
                con.rollback();
                return -1;
            }

            Map<Integer, Flor> floresValidadas = new HashMap<>();
            double importeTotal = 0.0;

            for (Map.Entry<Integer, Integer> entry : cantidadesPorFlor.entrySet()) {
                int idFlor = entry.getKey();
                int cantidadTotal = entry.getValue();

                Flor flor = florDAO.buscarParaVenta(con, idFlor);

                if (flor == null) {
                    System.out.println("No existe la flor con id: " + idFlor);
                    con.rollback();
                    return -1;
                }

                if (flor.getCantidad() < cantidadTotal) {
                    System.out.println("Stock insuficiente para la flor: " + flor.getNombre());
                    con.rollback();
                    return -1;
                }

                floresValidadas.put(idFlor, flor);
                importeTotal += flor.getPrecio() * cantidadTotal;
            }

            Compra compra = new Compra(0, idTrabajador, idCliente, metodoPagoNormalizado, fecha, importeTotal);
            int idCompraGenerado = compraDAO.insertar(con, compra);

            if (idCompraGenerado <= 0) {
                System.out.println("No se pudo registrar la compra.");
                con.rollback();
                return -1;
            }

            for (Map.Entry<Integer, Integer> entry : cantidadesPorFlor.entrySet()) {
                FlorCompra detalle = new FlorCompra(idCompraGenerado, entry.getKey(), entry.getValue());
                boolean detalleInsertado = florCompraDAO.insertar(con, detalle);
                if (!detalleInsertado) {
                    System.out.println("No se pudo insertar el detalle de la compra.");
                    con.rollback();
                    return -1;
                }

                Flor flor = floresValidadas.get(detalle.getIdFlor());
                int nuevoStock = flor.getCantidad() - detalle.getCantidad();

                boolean stockActualizado = florDAO.actualizarStock(con, detalle.getIdFlor(), nuevoStock);
                if (!stockActualizado) {
                    System.out.println("No se pudo actualizar el stock de la flor con id: " + detalle.getIdFlor());
                    con.rollback();
                    return -1;
                }
            }

            con.commit();
            return idCompraGenerado;

        } catch (SQLException e) {
            if (con != null) {
                try {
                    con.rollback();
                } catch (SQLException ex) {
                    System.out.println("Error al hacer rollback: " + ex.getMessage());
                }
            }

            System.out.println("Error al registrar la venta: " + e.getMessage());
            return -1;

        } finally {
            if (con != null) {
                try {
                    con.close();
                } catch (SQLException e) {
                    System.out.println("Error al cerrar la conexión: " + e.getMessage());
                }
            }
        }
    }

    private boolean datosCabeceraValidos(int idTrabajador, int idCliente, String metodoPago, Date fecha) {
        if (idTrabajador <= 0) {
            System.out.println("El id del trabajador debe ser mayor que 0.");
            return false;
        }

        if (idCliente <= 0) {
            System.out.println("El id del cliente debe ser mayor que 0.");
            return false;
        }

        if (metodoPago == null || metodoPago.isBlank()) {
            System.out.println("El método de pago no puede estar vacío.");
            return false;
        }

        if (!metodoPago.equals("efectivo") && !metodoPago.equals("tarjeta") && !metodoPago.equals("transferencia")) {
            System.out.println("Método de pago no válido. Valores permitidos: efectivo, tarjeta, transferencia.");
            return false;
        }

        if (fecha == null) {
            System.out.println("La fecha no puede ser nula.");
            return false;
        }

        return true;
    }
}