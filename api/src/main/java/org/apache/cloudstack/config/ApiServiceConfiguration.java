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
package org.apache.cloudstack.config;

import com.cloud.exception.InvalidParameterValueException;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.Configurable;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public class ApiServiceConfiguration implements Configurable {
    protected static Logger LOGGER = LogManager.getLogger(ApiServiceConfiguration.class);
    public static final ConfigKey<String> ManagementServerAddresses = new ConfigKey<>(String.class, "host", "Advanced", "localhost", "The ip address of management server. This can also accept comma separated addresses.", true, ConfigKey.Scope.Global, null, null, null, null, null, ConfigKey.Kind.CSV, null);
    public static final ConfigKey<String> ApiServletPath = new ConfigKey<String>("Advanced", String.class, "endpoint.url", "http://localhost:8080/client/api",
            "API end point. Can be used by CS components/services deployed remotely, for sending CS API requests", true);
    public static final ConfigKey<Long> DefaultUIPageSize = new ConfigKey<Long>("Advanced", Long.class, "default.ui.page.size", "20",
            "The default pagesize to be used by UI and other clients when making list* API calls", true, ConfigKey.Scope.Global);
    public static final ConfigKey<Boolean> ApiSourceCidrChecksEnabled = new ConfigKey<>("Advanced", Boolean.class, "api.source.cidr.checks.enabled",
            "true", "Are the source checks on API calls enabled (true) or not (false)? See api.allowed.source.cidr.list", true, ConfigKey.Scope.Global);
    public static final ConfigKey<String> ApiAllowedSourceCidrList = new ConfigKey<>(String.class, "api.allowed.source.cidr.list", "Advanced",
            "0.0.0.0/0,::/0", "Comma separated list of IPv4/IPv6 CIDRs from which API calls can be performed. Can be set on Global and Account levels.", true, ConfigKey.Scope.Account, null, null, null, null, null, ConfigKey.Kind.CSV, null);
    public static final ConfigKey<Boolean> ErrorMessageMetadataPreferToString = new ConfigKey<>("Advanced", Boolean.class,
            "error.message.metadata.prefer.tostring", "false",
            "When true, structured error message metadata values prefer the object's toString() representation " +
                    "over reflection-based display-name lookup (getDisplayName/getName/getDisplayText). " +
                    "Requires a management server restart to take effect.", false, ConfigKey.Scope.Global);
    public static final ConfigKey<Boolean> ErrorMessageMetadataIncludeIdForAdmins = new ConfigKey<>("Advanced", Boolean.class,
            "error.message.metadata.include.id.for.admins", "true",
            "When true, root admins additionally see the internal database ID (alongside the UUID) for objects " +
                    "referenced in structured error message metadata. Requires a management server restart to take effect.",
            false, ConfigKey.Scope.Global);

    public static final ConfigKey<Boolean> ApiLegacyAlgorithmSupported = new ConfigKey<>("Advanced", Boolean.class, "api.legacy.algorithm.supported",
            "true", "In older versions, the CloudStack API server used the HmacSHA1 algorithm to sign and validate requests. " +
            "If this setting is enabled, HmacSHA1 will remain supported (alongside the newer HmacSHA512 algorithm), ensuring compatibility with tools " +
            "such as CloudMonkey, cloudstack-go, and other third-party projects. " +
            "If disabled, only the HmacSHA512 algorithm will be supported.", true, ConfigKey.Scope.Global);

    public static void validateEndpointUrl() {
        String csUrl = getApiServletPathValue();
        if (StringUtils.isBlank(csUrl) || StringUtils.containsAny(csUrl, "localhost", "127.0.0.1", "[::1]")) {
            LOGGER.error("Global setting [{}] cannot contain localhost or be blank. Current value: {}", ApiServletPath.key(), csUrl);
            throw new InvalidParameterValueException("Unable to complete this operation. Contact your cloud admin.");
        }
    }

    public static String getApiServletPathValue() {
        return ApiServletPath.value();
    }

    @Override
    public String getConfigComponentName() {
        return ApiServiceConfiguration.class.getSimpleName();
    }

    @Override
    public ConfigKey<?>[] getConfigKeys() {
        return new ConfigKey<?>[] {ManagementServerAddresses, ApiServletPath, DefaultUIPageSize, ApiSourceCidrChecksEnabled, ApiAllowedSourceCidrList,
                ErrorMessageMetadataPreferToString, ErrorMessageMetadataIncludeIdForAdmins, ApiLegacyAlgorithmSupported};
    }

}
