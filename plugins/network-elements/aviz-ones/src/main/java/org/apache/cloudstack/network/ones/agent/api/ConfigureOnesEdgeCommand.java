//
// Licensed to the Apache Software Foundation (ASF) under one
// or more contributor license agreements.  See the NOTICE file
// distributed with this work for additional information
// regarding copyright ownership.  The ASF licenses this file
// to you under the Apache License, Version 2.0 (the
// "License"); you may not use this file except in compliance
// with the License.  You may obtain a copy of the License at
//
//   http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.
//

package org.apache.cloudstack.network.ones.agent.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.cloud.agent.api.Command;

/**
 * The whole edge of one ONES tenant on the Aviz Gateway, as CloudStack wants it: outbound
 * translation onto the network's source NAT address, port forwards, load-balancer VIPs and the
 * firewall rules that guard them. The resource makes the gateway match it; anything of the
 * tenant's that is not listed (VIPs, firewall rules this plugin made) is removed.
 */
public class ConfigureOnesEdgeCommand extends Command {

    /** One inbound mapping: external:externalPort -> local:localPort. */
    public static class PortMapping {
        private final String external;
        private final String local;
        private final String protocol;
        private final int externalPort;
        private final int localPort;

        public PortMapping(final String external, final String local, final String protocol, final int externalPort, final int localPort) {
            this.external = external;
            this.local = local;
            this.protocol = protocol;
            this.externalPort = externalPort;
            this.localPort = localPort;
        }

        public String getExternal() {
            return external;
        }

        public String getLocal() {
            return local;
        }

        public String getProtocol() {
            return protocol;
        }

        public int getExternalPort() {
            return externalPort;
        }

        public int getLocalPort() {
            return localPort;
        }

        @Override
        public boolean equals(final Object o) {
            if (!(o instanceof PortMapping)) {
                return false;
            }
            PortMapping m = (PortMapping) o;
            return externalPort == m.externalPort && localPort == m.localPort && Objects.equals(external, m.external)
                    && Objects.equals(local, m.local) && Objects.equals(protocol, m.protocol);
        }

        @Override
        public int hashCode() {
            return Objects.hash(external, local, protocol, externalPort, localPort);
        }

        @Override
        public String toString() {
            return external + ":" + externalPort + "/" + protocol + " -> " + local + ":" + localPort;
        }
    }

    /** A load-balanced address and port in front of the tenant's servers. */
    public static class Vip {
        private final String name;
        private final String address;
        private final int port;
        private final String protocol;
        private final int backendPort;
        private final List<String> backends;
        private final boolean sourceSticky;

        public Vip(final String name, final String address, final int port, final String protocol, final int backendPort,
                final List<String> backends, final boolean sourceSticky) {
            this.name = name;
            this.address = address;
            this.port = port;
            this.protocol = protocol;
            this.backendPort = backendPort;
            this.backends = new ArrayList<>(backends);
            this.sourceSticky = sourceSticky;
        }

        public String getName() {
            return name;
        }

        public String getAddress() {
            return address;
        }

        public int getPort() {
            return port;
        }

        public String getProtocol() {
            return protocol;
        }

        public int getBackendPort() {
            return backendPort;
        }

        public List<String> getBackends() {
            return backends;
        }

        public boolean isSourceSticky() {
            return sourceSticky;
        }

        @Override
        public String toString() {
            return name + " " + address + ":" + port + "/" + protocol + " -> " + backends + ":" + backendPort;
        }
    }

    /**
     * A gateway firewall rule. The gateway filters inbound traffic after translation, so a rule
     * names the local address and port a mapping leads to, not the public ones.
     */
    public static class FirewallRule {
        private final String name;
        private final String source;
        private final String destination;
        private final String protocol;
        private final int port;
        private final boolean permit;

        public FirewallRule(final String name, final String source, final String destination, final String protocol, final int port,
                final boolean permit) {
            this.name = name;
            this.source = source;
            this.destination = destination;
            this.protocol = protocol;
            this.port = port;
            this.permit = permit;
        }

        public String getName() {
            return name;
        }

        public String getSource() {
            return source;
        }

        public String getDestination() {
            return destination;
        }

        public String getProtocol() {
            return protocol;
        }

        public int getPort() {
            return port;
        }

        public boolean isPermit() {
            return permit;
        }

        @Override
        public String toString() {
            return name + ": " + (permit ? "permit " : "deny ") + source + " -> " + destination + " " + protocol + "/" + port;
        }
    }

    private final String tenantName;
    private final String sourceNatAddress;
    private final List<PortMapping> portMappings;
    private final List<Vip> vips;
    private final List<FirewallRule> firewallRules;

    /**
     * @param sourceNatAddress the address outbound traffic leaves on; null takes the tenant's
     *                         internet access away (and with it every port mapping)
     */
    public ConfigureOnesEdgeCommand(final String tenantName, final String sourceNatAddress, final List<PortMapping> portMappings,
            final List<Vip> vips, final List<FirewallRule> firewallRules) {
        this.tenantName = tenantName;
        this.sourceNatAddress = sourceNatAddress;
        this.portMappings = new ArrayList<>(portMappings);
        this.vips = new ArrayList<>(vips);
        this.firewallRules = new ArrayList<>(firewallRules);
    }

    @Override
    public boolean executeInSequence() {
        return true;
    }

    public String getTenantName() {
        return tenantName;
    }

    public String getSourceNatAddress() {
        return sourceNatAddress;
    }

    public List<PortMapping> getPortMappings() {
        return portMappings;
    }

    public List<Vip> getVips() {
        return vips;
    }

    public List<FirewallRule> getFirewallRules() {
        return firewallRules;
    }
}
