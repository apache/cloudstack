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
| network CIDR | the tenant subnet (NIC netmasks) |
| CIDR | the tenant's compute IP pool, a part of the subnet: every address CloudStack gives out (NICs, secondary IPs) comes from it, and the rest of the subnet belongs to the fabric. This is CloudStack's reserved-IP-range layout. An instance may ask for an address in the pool, not outside it |
| gateway | the gateway ONES reports for the tenant |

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

Every address of the compute pool is CloudStack's, from the first one. Tenant names are `cs` followed by ten hex digits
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
   `UserData` by `VirtualRouter`. Not `specifyvlan` (ONES chooses the tenant VLAN) and not
   `specifyipranges` (addresses come from the ONES pool): such offerings are refused. Every other service in the offering must be by `AvizOnes`: a virtual
   router's SourceNat would take the fabric's gateway address, and its firewall never sees the
   gateway's traffic, so such mixes are refused.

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
| Lb | one VIP per load-balancer rule with every member as a backend; round robin, tcp or udp (a rule created without a `protocol`, or with an empty one, is tcp), `SourceBased` stickiness. The gateway health-checks the members when ONES gave the tenant a loopback on the gateway, else the VIP goes unchecked; its probe is TCP, so UDP VIPs are never checked. A VIP cannot use the source NAT address (nor can `updateNetwork sourcenatip` move it onto a VIP), and a member's private port serves one VIP only (no second VIP and no port forward to it). A VIP admits every source: a rule's `cidrlist` is refused; limit sources with ingress firewall rules |
| Firewall | ingress rules: the gateway filters after translation, so each mapped VM address and port gets a deny for any source and a permit per allowed source CIDR (just the permit when any source is allowed). A mapping no ingress rule covers stays closed. Two port forwards to one VM port must allow the same sources: after translation the gateway cannot tell them apart |

All public addresses are CloudStack's own: give the zone a public IP range the gateway's uplink
announces. The plugin works out the tenant's whole edge from CloudStack's records whenever an
address, port forward, load-balancer or firewall rule changes (and when the network's first host
joins the tenant, or the network restarts: `restartNetwork`, or an `updateNetwork` that restarts
it such as a new `sourcenatip`; a restart fails if its edge cannot be put back), and sends it in
one command; anything of the tenant's it made and that is no
longer wanted is removed. VIPs and firewall rules an operator adds on the gateway by hand are
left alone (the plugin changes only names it made). Gateway firewall rules are named after what
they do, so a change does not rewrite a rule in place: it adds the new rules, removes the permits it no longer wants before any mapping or
VIP changes, and removes old denies last. Shutting the network down takes its edge off the
gateway, under the lock rule changes take (a rule change that waited behind it is stored and sent
at the network's next start); while the gateway cannot be reached the shutdown fails and is
retried. A gateway reply that is not what its API returns (an error page instead of an apply
report, a list that is not a JSON array) fails the change or the cleanup instead of passing for
done. To give up on a gateway that is gone for good, clear `gatewayurl` with
`updateOnesProvider`: only that skips the cleanup (a gateway URL without a token fails it). Moving to
another gateway is refused while a network has its edge on the current one, since the old
gateway would keep that edge; the change is checked and stored under a lock every edge send
passes once its network is in use, so a network starting meanwhile does not put its edge on the
old gateway unseen. Clearing `gatewayurl` and then setting a new one is allowed (that is how a
lost gateway is replaced); networks already running get their edge on the new gateway with their
next rule change or a `restartNetwork`.

Configuration: give the provider the gateway, with an API token of role `operator` created for
CloudStack on the gateway (`POST /api/v1/tokens`):

```
updateOnesProvider id=<provider uuid> gatewayurl=https://gateway.example.com:8090 \
    gatewaytoken=<token> gatewaycacertpath=/etc/cloudstack/management/gateway-ca.pem
```

and put the services wanted by `AvizOnes` in the network offering. Only Connectivity is required;
PortForwarding needs SourceNat (the gateway keeps port forwards in the tenant's internet access),
and so does Lb (CloudStack gives an isolated network public addresses only with SourceNat);
without Firewall, forwarded ports and load balancers are open to every source. A rule the gateway
could not take is refused when it is created, even before the network's first instance runs;
CloudStack's API error is generic, the reason is in the management server log.

## Failure model

ONES and the Aviz Gateway are separate systems: no call to them is part of CloudStack's database
transaction, so a failure can leave the two sides apart. How the plugin deals with that:

- A change counts as done only when ONES or the gateway says so in its own reply format (ONES:
  an envelope that says it succeeded). Anything else (an error, an unexpected or empty reply, a
  timeout) is a failure, and the CloudStack operation fails so that it can be retried. Only a 404
  says a tenant does not exist: an unreadable tenant reply never leads to creating or deleting it.
- A step that fails partway undoes what it did (a tenant created, a host added, a VF assigned)
  where it can; a host that cannot leave its tenant gets back the same DPU VFs it had (its
  hypervisor is wired to them). When ONES's answer is lost, the change is treated as possibly made. An add or a
  removal ONES finds already done counts as done, and so does removing a server or tenant ONES no
  longer has, so these steps can be repeated.
- A network keeps its tenant and host records until ONES confirms they are gone; CloudStack
  retries the cleanup (network shutdown, the network garbage collector, destroy).
- What this does not cover: an undo that fails too, or a command whose answer CloudStack never got
  (the agent command timed out, or the management server stopped while ONES was working), can
  leave a tenant, a host in a tenant, or gateway objects that CloudStack does not record. The error
  or the management server log names them; remove them in ONES or on the gateway.
- Commands to one ONES provider run one at a time, in order: a long ONES operation delays other
  networks' host and edge changes, and a command that waits past its timeout fails and can be
  retried.

## Limitations of this version

- The provider APIs are for root administrators only. `deleteOnesProvider` keeps the provider
  if CloudStack cannot delete its controller host. A network whose creation overlaps the
  provider's deletion fails; its ONES tenant may then stay in ONES (the error names it). One
  short window stays open: CloudStack stores a new network in a transaction that ends after the
  plugin's part, so a deletion landing between the two goes through and the network is stored
  without its provider. Add the provider again to implement or delete that network (its tenant
  name is in the network's details).
- Live migration is not supported yet: the destination host is not added to the tenant, so an
  instance migrated to a host with no other instance of its network loses connectivity.
- Deploy the instances of one network one at a time: parallel deploys can pick the same address.
- The ONES login and controller settings cannot be changed after the provider is added.
- Hosts leave a tenant only when the network shuts down. When ONES's answer to adding or
  removing a host is lost, the plugin takes it as possibly done: a host being added is taken out
  again, a host being removed is put back (CloudStack keeps it recorded), and the step fails.
- `updateNetwork` cannot set `guestvmcidr` or `changecidr` on an ONES network (its CIDR is
  already the compute pool), nor move it to an offering ONES cannot run (not AvizOnes
  Connectivity, `specifyvlan`, `specifyipranges`, or mixed providers). It asks the guru through `NetworkGuru.validateNetworkUpdate`.
- The zone needs no guest CIDR: ONES addresses every network.
- A network spans at most about 40 hosts (the size of the `onesallocatedhosts` detail).
- The tenant is created before CloudStack stores the network. If storing it fails, the tenant
  stays in ONES (its name is in the management server log and its description names the network)
  and has to be deleted there. The management server also keeps a small in-memory record of that
  network until it restarts.
- CloudStack's egress default policy "deny" is not offered: the gateway filters ingress only, so
  such offerings are refused.

## Requirements on ONES

- The fabric runs with ONES tenant IPAM off: CloudStack, not ONES, configures the hypervisors.
- ONES, its login and the Aviz Gateway are reached over https only (the provider refuses
  `http://` URLs): the ONES password, its session token and the gateway token travel on them.
- The tenant gateway ONES reports must be the address the fabric routes the tenant on.

## Hosts behind a DPU

The plugin does the fabric side: it gives the tenant its own VF on the host's DPU, and the
tenant ends on the DPU. It does not connect the VM to that VF on the hypervisor: the KVM agent
still puts the VM's NIC on the bridge of the tenant VLAN, as on any VLAN guest network. Hosts
behind a DPU therefore need that VLAN wired to the tenant's VF on the hypervisor (for example by
a host service that reads the VF assignments from the DPU, or by SR-IOV). Without it, VMs on
those hosts have no connectivity. On a fabric ONES controls with DPUs, ONES assigns and releases
the VFs itself when a server joins or leaves a tenant; the plugin then leaves them to ONES.

## Tests

```
mvn -pl plugins/network-elements/aviz-ones test
```

The REST client is tested against a local fake ONES over TLS with throwaway certificates; the
guru, element and resource with mocks. No ONES controller is needed.
