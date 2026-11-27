<!--
 Licensed to the Apache Software Foundation (ASF) under one
 or more contributor license agreements.  See the NOTICE file
 distributed with this work for additional information
 regarding copyright ownership.  The ASF licenses this file
 to you under the Apache License, Version 2.0 (the
 "License"); you may not use this file except in compliance
 with the License.  You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

 Unless required by applicable law or agreed to in writing,
 software distributed under the License is distributed on an
 "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 KIND, either express or implied.  See the License for the
 specific language governing permissions and limitations
 under the License.
 -->

# Aviz ONES Network Plugin

Integrates Apache CloudStack with the **Aviz ONES** fabric manager, which runs the leaf-spine
fabric of GPU clusters built on the NVIDIA Spectrum-X reference architecture. An isolated guest
network in CloudStack is one **ONES tenant**: ONES isolates the tenant on the fabric (its own
VRF, VXLAN VNIs and north-south VLAN) and chooses its subnet; CloudStack runs the VMs and the
virtual router on it.

Scope: tenant lifecycle (create, delete) and the membership of hypervisor hosts in a tenant,
including the tenant's VF on a host's DPU where the hosts sit behind DPUs. InfiniBand (UFM) and
NVLink (NMX-C) configuration through ONES are out of scope.

## How a network maps onto a tenant

ONES, not CloudStack, chooses everything about a tenant: VLAN, VNIs, subnet, compute IP pool
and gateway. The plugin therefore creates the tenant when the network is created and takes the
network's addressing from ONES:

| CloudStack | From ONES |
|---|---|
| broadcast URI `vlan://<id>` | the tenant's north-south VLAN, which ONES trunks to the hypervisors' leaf ports and maps into the tenant's VRF; the KVM host tags it like any VLAN guest network |
| CIDR | the tenant subnet |
| gateway | the gateway ONES reports for the tenant |
| NIC addresses | only from the tenant's compute IP pool, a part of the subnet; the rest belongs to the fabric. An instance may ask for an address in the pool, not outside it |

CloudStack asks for `gateway`/`netmask` when an isolated network is created from an offering
without SourceNat, before ONES has chosen the subnet. There a placeholder is passed: a gateway
outside the subnet ONES assigns (e.g. `10.255.255.1`/`255.255.255.0`) is ignored and the network
takes ONES's subnet and gateway; a gateway inside that subnet is used as given. Offerings with
SourceNat need neither.

Lifecycle:

| Network event | ONES |
|---|---|
| design (createNetwork) | create the tenant and wait for the operation to finish; on any later failure the tenant is deleted again |
| setup | record tenant name, VLAN, pool and L3 VNI in `network_details` |
| implement | put the network on the tenant's VLAN |
| allocate | pick NIC addresses from the tenant's pool |
| element prepare (a VM on a host) | add the host to the tenant, once per host, as a shared server (one hypervisor carries many tenants); on a host behind a DPU, also give the tenant one free VF of that DPU |
| shutdown | take the network's hosts out of the tenant, releasing their DPU VFs |
| trash (deleteNetwork) | delete the tenant |

In compute pools of a /27 or bigger the first nine addresses are left unused for the operator;
smaller pools are used from the first address. Tenant names are `cs` followed by ten hex digits
(ONES allows at most twelve characters).

## Design

The ONES controller is registered per physical network as a device, represented by a
pseudo-host (type `L2Networking`); every call to ONES goes through the agent Command/Answer
framework, as in the other SDN provider plugins.

| Class | Role |
|---|---|
| `OnesProviderVO` / `OnesProviderDao` | one row per registered controller in `ones_providers`; password and tokens stored encrypted |
| `AddOnesProviderCmd`, `UpdateOnesProviderCmd`, `DeleteOnesProviderCmd`, `ListOnesProvidersCmd` | provider API |
| `OnesResource` | the controller's `ServerResource`; dispatches the commands to the REST client |
| `CreateOnesTenantCommand`, `DeleteOnesTenantCommand`, `AllocateOnesServersCommand`, `DeallocateOnesServersCommand` | the southbound operations |
| `OnesApiClientImpl` | ONES REST client: logs in with a ONES user (and again on a 401); every change is sent asynchronously (`Prefer: respond-async`) and its operation polled until it finishes; TLS is always verified, optionally with a client certificate |
| `OnesGuestNetworkGuru` | the network lifecycle above |
| `OnesElement` | provider and services; adds hosts to the tenant as VMs are placed; keeps the tenant's edge in step |
| `OnesEdgeBuilder`, `ConfigureOnesEdgeCommand`, `RemoveOnesEdgeCommand` | the tenant's edge as CloudStack wants it, sent through the resource |
| `AvizGatewayClient` | Aviz Gateway REST client (API token, verified TLS) |

Host membership is kept in `network_details` (`onestenantname`, `onesallocatedhosts`), not in a
table of its own.

## Configuration

1. Physical network: isolation method `ONES`, and the `AvizOnes` service provider added and
   enabled:

   ```
   addNetworkServiceProvider name=AvizOnes physicalnetworkid=<uuid>
   updateNetworkServiceProvider id=<provider uuid> state=Enabled
   ```

2. Register the ONES controller. The URL's host name must match the ONES server certificate
   (the default ONES certificate names `ones-fm`); give `cacertpath` when that certificate is
   not trusted by the JVM:

   ```
   addOnesProvider physicalnetworkid=<uuid> name=ones1 url=https://ones.example.com:8443 \
       fabricname=<fabric> username=<ONES user> password=<password> \
       cacertpath=/etc/cloudstack/management/ones-ca.pem
   ```

   `clientcertpath`/`clientkeypath` add a TLS client certificate; `loginurl` overrides the
   login endpoint (default `https://<host of url>/api/user/login`: the ONES UI on the default
   HTTPS port, not the Fabric Manager port of `url`).

3. Network offering: guest type Isolated, `Connectivity` by `AvizOnes`; `Dhcp`, `Dns` and
   `UserData` by `VirtualRouter`.

4. Create networks from that offering with a placeholder `gateway`/`netmask` (see above); with
   SourceNat in the offering, without them.

## Edge services on the Aviz Gateway (optional, experimental)

A ONES tenant reaches the outside through an Aviz Gateway: ONES puts each tenant on the gateway
(its edge configurator) once a server joined the tenant. On top of that the plugin offers, by
the `AvizOnes` provider:

| Service | On the gateway |
|---|---|
| SourceNat | the tenant's internet access, translating outbound traffic onto the network's source NAT address |
| PortForwarding | one inbound mapping per port of each rule (at most 256 ports per rule) |
| Lb | one VIP per load-balancer rule with every member as a backend; round robin, tcp or udp, `SourceBased` stickiness. The gateway health-checks the members when ONES gave the tenant a loopback on the gateway, else the VIP goes unchecked. A VIP cannot use the source NAT address, and a member's private port serves one VIP only (no second VIP and no port forward to it) |
| Firewall | ingress rules: the gateway filters after translation, so each mapped VM address and port gets a deny for any source and a permit per allowed source CIDR (just the permit when any source is allowed). A mapping no ingress rule covers stays closed. Two port forwards to one VM port must allow the same sources: after translation the gateway cannot tell them apart |

All public addresses are CloudStack's own: give the zone a public IP range the gateway's uplink
announces. The plugin works out the tenant's whole edge from CloudStack's records whenever an
address, port forward, load-balancer or firewall rule changes (and when the network's first host
joins the tenant), and sends it in one command; anything of the tenant's it made and that is no
longer wanted is removed. VIPs and firewall rules an operator adds on the gateway by hand are
never touched. Gateway firewall rules are named after what they do, so a change adds new rules
before it removes old ones and never rewrites a rule in place. Shutting the network down takes its
edge off the gateway; while the gateway cannot be reached the shutdown fails and is retried (to
give up on a gateway that is gone for good, clear `gatewayurl` with `updateOnesProvider`).

Configuration: give the provider the gateway, with an API token of role `operator` created for
CloudStack on the gateway (`POST /api/v1/tokens`):

```
updateOnesProvider id=<provider uuid> gatewayurl=https://gateway.example.com:8090 \
    gatewaytoken=<token> gatewaycacertpath=/etc/cloudstack/management/gateway-ca.pem
```

and put the services wanted by `AvizOnes` in the network offering. Only Connectivity is required;
PortForwarding needs SourceNat (the gateway keeps port forwards in the tenant's internet access);
without Firewall, forwarded ports and load balancers are open to every source. A rule the gateway
could not take is refused when it is created, even before the network's first instance runs;
CloudStack's API error is generic, the reason is in the management server log.

## Limitations of this version

- The provider APIs are for root administrators only.
- Live migration is not supported yet: the destination host is not added to the tenant, so an
  instance migrated to a host with no other instance of its network loses connectivity.
- Deploy the instances of one network one at a time: parallel deploys can pick the same address.
- The ONES login and controller settings cannot be changed after the provider is added.
- Hosts leave a tenant only when the network shuts down.
- A network spans at most about 40 hosts (the size of the `onesallocatedhosts` detail).
- The tenant is created before CloudStack stores the network. If storing it fails, the tenant
  stays in ONES (its name is in the management server log and its description names the network)
  and has to be deleted there.

## Requirements on ONES

- The fabric runs with ONES tenant IPAM off: CloudStack, not ONES, configures the hypervisors.
- The tenant gateway ONES reports must be the address the fabric routes the tenant on.

## Tests

```
mvn -pl plugins/network-elements/aviz-ones test
```

The REST client is tested against a local fake ONES over TLS with throwaway certificates; the
guru, element and resource with mocks. No ONES controller is needed.
