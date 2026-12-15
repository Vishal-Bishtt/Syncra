package com.syncra.network.discovery;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Resolves active, non-loopback IPv4 network interfaces and their directed subnet
 * broadcast addresses so UDP discovery works reliably on multi-NIC Windows/Linux hosts.
 */
public final class NetworkInterfaceResolver {

    private NetworkInterfaceResolver() {
    }

    /**
     * Returns directed IPv4 broadcast addresses for all active physical/Wi-Fi interfaces,
     * falling back to {@code 255.255.255.255} if none are found.
     */
    public static List<InetAddress> resolveBroadcastAddresses() {
        Set<InetAddress> targets = new LinkedHashSet<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                if (!isUsableInterface(nif)) {
                    continue;
                }
                for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    if (ia.getAddress() instanceof Inet4Address && ia.getBroadcast() != null) {
                        targets.add(ia.getBroadcast());
                    }
                }
            }
        } catch (SocketException ignored) {
            // Fall through to 255.255.255.255 fallback
        }

        if (targets.isEmpty()) {
            try {
                targets.add(InetAddress.getByName("255.255.255.255"));
            } catch (UnknownHostException ignored) {
                // Should never occur for literal IPv4 broadcast
            }
        }
        return List.copyOf(targets);
    }

    /**
     * Returns active non-loopback IPv4 host addresses for display in the UI.
     */
    public static List<String> resolveLocalIpv4Addresses() {
        List<String> addresses = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                if (!isUsableInterface(nif)) {
                    continue;
                }
                for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    if (ia.getAddress() instanceof Inet4Address ipv4) {
                        addresses.add(ipv4.getHostAddress());
                    }
                }
            }
        } catch (SocketException ignored) {
            // Return whatever was collected
        }
        return List.copyOf(addresses);
    }

    private static boolean isUsableInterface(NetworkInterface nif) throws SocketException {
        return nif.isUp() && !nif.isLoopback() && !nif.isVirtual() && !nif.isPointToPoint();
    }
}
