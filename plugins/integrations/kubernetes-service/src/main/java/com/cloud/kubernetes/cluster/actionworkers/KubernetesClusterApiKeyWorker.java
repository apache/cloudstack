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
package com.cloud.kubernetes.cluster.actionworkers;

import org.apache.commons.lang3.StringUtils;

import com.cloud.kubernetes.cluster.KubernetesCluster;
import com.cloud.kubernetes.cluster.KubernetesClusterManagerImpl;
import com.cloud.utils.Pair;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.ssh.SshHelper;

/**
 * Replaces the API key pair used by the CloudStack components (cloud provider, CSI driver, autoscaler) of a running cluster.
 */
public class KubernetesClusterApiKeyWorker extends KubernetesClusterActionWorker {

    // The script waits for the restarted components to be ready
    private static final int ROTATE_TIMEOUT_MS = 15 * 60 * 1000;

    public KubernetesClusterApiKeyWorker(final KubernetesCluster kubernetesCluster, final KubernetesClusterManagerImpl clusterManager) {
        super(kubernetesCluster, clusterManager);
    }

    public void replaceKeys(String[] newKeys) throws CloudRuntimeException {
        sshKeyFile = getManagementServerSshPublicKeyFile();
        Pair<String, Integer> publicIpSshPort = getKubernetesClusterServerIpSshPort(null);
        publicIpAddress = publicIpSshPort.first();
        sshPort = publicIpSshPort.second();
        if (StringUtils.isEmpty(publicIpAddress)) {
            throw new CloudRuntimeException(String.format("Unable to retrieve the public IP of Kubernetes cluster: %s", kubernetesCluster.getName()));
        }

        // Nodes of existing clusters may have an older script which cannot replace the secret
        deploySecretsScriptFile = retrieveScriptFile(deploySecretsScriptFilename);
        Pair<Boolean, String> result;
        try {
            copyScriptFile(publicIpAddress, sshPort, deploySecretsScriptFile, deploySecretsScriptFilename);
            result = SshHelper.sshExecute(publicIpAddress, sshPort, getControlNodeLoginUser(), sshKeyFile, null,
                    getCloudStackSecretCommand(newKeys) + " --replace", 10000, 10000, ROTATE_TIMEOUT_MS);
        } catch (Exception e) {
            throw new CloudRuntimeException(String.format("Failed to replace the API key in Kubernetes cluster: %s", kubernetesCluster.getName()), e);
        } finally {
            deploySecretsScriptFile.delete();
        }
        if (!result.first()) {
            throw new CloudRuntimeException(String.format("Failed to replace the API key in Kubernetes cluster: %s: %s",
                    kubernetesCluster.getName(), result.second()));
        }
    }
}
