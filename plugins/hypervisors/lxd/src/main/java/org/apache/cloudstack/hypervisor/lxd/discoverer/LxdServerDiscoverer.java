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

package org.apache.cloudstack.hypervisor.lxd.discoverer;

import com.cloud.agent.api.StartupCommand;
import com.cloud.agent.api.StartupRoutingCommand;
import com.cloud.exception.DiscoveryException;
import com.cloud.host.HostVO;
import com.cloud.hypervisor.Hypervisor.HypervisorType;
import com.cloud.resource.Discoverer;
import com.cloud.resource.DiscovererBase;
import com.cloud.resource.ResourceStateAdapter;
import com.cloud.resource.ServerResource;
import com.cloud.resource.UnableDeleteHostException;

import org.apache.cloudstack.hypervisor.lxd.resource.LxdResource;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import javax.naming.ConfigurationException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Discoverer implementation for finding and registering LXD / Incus hypervisor hosts.
 */
@Component
public class LxdServerDiscoverer extends DiscovererBase implements Discoverer, ResourceStateAdapter {
    @Override
    public boolean configure(String name, Map<String, Object> params) throws ConfigurationException {
        super.configure(name, params);
        _resourceMgr.registerResourceStateAdapter(this.getClass().getSimpleName(), this);
        return true;
    }

    @Override
    public boolean stop() {
        _resourceMgr.unregisterResourceStateAdapter(this.getClass().getSimpleName());
        return super.stop();
    }

    @Override
    public Map<? extends ServerResource, Map<String, String>> find(long dcId, Long podId, Long clusterId, URI url, String username, String password, List<String> hostTags)
            throws DiscoveryException {
        if (url == null || StringUtils.isBlank(url.getHost())) {
            throw new DiscoveryException("Invalid LXD/Incus host URI: " + url);
        }
        logger.info("Discovering LXD/Incus host at URL: {}", url);

        String host = url.getHost();
        String ipAddress;
        try {
            ipAddress = InetAddress.getByName(host).getHostAddress();
        } catch (UnknownHostException e) {
            throw new DiscoveryException("Unable to resolve LXD/Incus host '" + host + "': " + e.getMessage(), e);
        }

        String guid = UUID.nameUUIDFromBytes((HypervisorType.LXD.name() + ":" + ipAddress + ":" + dcId).getBytes(StandardCharsets.UTF_8)).toString();

        LxdResource resource = new LxdResource();
        Map<String, Object> params = new HashMap<>();
        params.put("guid", guid);
        params.put("zoneId", String.valueOf(dcId));
        if (clusterId != null) {
            params.put("clusterId", String.valueOf(clusterId));
        }
        if (podId != null) {
            params.put("podId", String.valueOf(podId));
        }
        params.put("ipaddress", ipAddress);
        params.put("url", url.toString());

        try {
            resource.configure("lxd-" + host, params);
        } catch (ConfigurationException e) {
            throw new DiscoveryException("Failed to configure LXD ServerResource: " + e.getMessage(), e);
        }

        Map<String, String> details = new HashMap<>();
        details.put("url", url.toString());
        details.put("ipaddress", ipAddress);
        details.put("guid", guid);
        if (StringUtils.isNotBlank(username)) {
            details.put("username", username);
        }
        details.put("hypervisor", HypervisorType.LXD.name());

        Map<ServerResource, Map<String, String>> resources = new HashMap<>();
        resources.put(resource, details);
        return resources;
    }

    @Override
    public void postDiscovery(List<HostVO> hosts, long msId) {
        logger.info("LXD/Incus host post discovery completed for {} hosts.", hosts != null ? hosts.size() : 0);
    }

    @Override
    public boolean matchHypervisor(String hypervisor) {
        if (hypervisor == null) {
            return true;
        }
        return getHypervisorType().toString().equalsIgnoreCase(hypervisor);
    }

    @Override
    public HypervisorType getHypervisorType() {
        return HypervisorType.LXD;
    }

    @Override
    public HostVO createHostVOForConnectedAgent(HostVO host, StartupCommand[] cmd) {
        return null;
    }

    @Override
    public HostVO createHostVOForDirectConnectAgent(HostVO host, StartupCommand[] startup, ServerResource resource,
                    Map<String, String> details, List<String> hostTags) {
        if (startup == null || startup.length == 0 || !(startup[0] instanceof StartupRoutingCommand)) {
            return null;
        }
        StartupRoutingCommand ssCmd = (StartupRoutingCommand) startup[0];
        if (ssCmd.getHypervisorType() != HypervisorType.LXD) {
            return null;
        }
        return _resourceMgr.fillRoutingHostVO(host, ssCmd, HypervisorType.LXD, details, hostTags);
    }

    @Override
    public DeleteHostAnswer deleteHost(HostVO host, boolean isForced, boolean isForceDeleteStorage) throws UnableDeleteHostException {
        if (host.getHypervisorType() != HypervisorType.LXD) {
            return null;
        }
        return new DeleteHostAnswer(true);
    }
}
