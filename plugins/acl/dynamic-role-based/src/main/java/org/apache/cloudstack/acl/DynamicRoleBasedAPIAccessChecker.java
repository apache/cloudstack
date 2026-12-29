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
package org.apache.cloudstack.acl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.inject.Inject;
import javax.naming.ConfigurationException;

import org.apache.cloudstack.acl.apikeypair.ApiKeyPair;
import org.apache.cloudstack.acl.apikeypair.ApiKeyPairPermission;
import org.apache.cloudstack.acl.RolePermissionEntity.Permission;
import org.apache.cloudstack.api.APICommand;
import org.apache.cloudstack.utils.cache.LazyCache;
import org.apache.commons.lang3.StringUtils;

import com.cloud.exception.PermissionDeniedException;
import com.cloud.exception.UnavailableCommandException;
import com.cloud.user.Account;
import com.cloud.user.AccountService;
import com.cloud.user.User;
import com.cloud.utils.Pair;
import com.cloud.utils.component.AdapterBase;
import com.cloud.utils.component.PluggableService;

public class DynamicRoleBasedAPIAccessChecker extends AdapterBase implements APIAclChecker {
    @Inject
    private AccountService accountService;
    @Inject
    private RoleService roleService;

    private List<PluggableService> services;
    private Map<RoleType, Set<String>> annotationRoleBasedApisMap = new HashMap<>();

    private LazyCache<Long, Account> accountCache;
    private LazyCache<Long, Pair<Role, List<RolePermission>>> rolePermissionsCache;
    private int cachePeriod;

    protected DynamicRoleBasedAPIAccessChecker() {
        super();
        for (RoleType roleType : RoleType.values()) {
            annotationRoleBasedApisMap.put(roleType, new HashSet<>());
        }
    }

    @Override
    public void refreshRoleCacheOnPermissionsChange(Role role) {
        invalidateRolePermissionsCache(role.getId());
    }

    @Override
    public List<String> getApisAllowedToUser(Role role, User user, List<String> apiNames) throws PermissionDeniedException {
        if (!isEnabled()) {
            return apiNames;
        }

        List<RolePermission> allPermissions = roleService.findAllPermissionsBy(role.getId());
        List<RolePermissionEntity> allPermissionEntities = allPermissions.stream().map(permission -> (RolePermissionEntity) permission)
                .collect(Collectors.toList());

        List<String> allowedApis = new ArrayList<>();
        for (String api : apiNames) {
            if (checkApiPermissionByRole(role, api, allPermissionEntities, false)) {
                allowedApis.add(api);
            }
        }
        return allowedApis;
    }

    @Override
    public List<String> getApisAllowedToAccount(Account account, List<String> apiNames) {
        if (!isEnabled()) {
            return apiNames;
        }
        Pair<Role, List<RolePermission>> roleAndPermissions = getRolePermissionsUsingCache(account.getRoleId());
        final Role accountRole = roleAndPermissions.first();
        if (accountRole == null) {
            throw new PermissionDeniedException("The account [" + account + "] has role null or unknown.");
        }
        if (accountRole.getRoleType() == RoleType.Admin && accountRole.getId() == RoleType.Admin.getId()) {
            return apiNames;
        }
        List<RolePermission> allPermissions = roleAndPermissions.second();
        List<RolePermissionEntity> allPermissionEntities = allPermissions.stream().map(permission -> (RolePermissionEntity) permission)
                .collect(Collectors.toList());

        List<String> allowedApis = new ArrayList<>();
        for (String api : apiNames) {
            if (checkApiPermissionByRole(accountRole, api, allPermissionEntities, false)) {
                allowedApis.add(api);
            }
        }
        return allowedApis;
    }

    /**
     * Checks if the given Role of an Account has the allowed permission for the given API.
     *
     * @param role to be used on the verification
     * @param apiName to be verified
     * @param allPermissions list of role permissions for the given role
     * @return if the role has the permission for the API
     */
    public boolean checkApiPermissionByRole(Role role, String apiName, List<RolePermissionEntity> allPermissions, boolean keyPairOverride) {
        for (RolePermissionEntity permission : allPermissions) {
            if (!permission.getRule().matches(apiName)) {
                continue;
            }

            if (!Permission.ALLOW.equals(permission.getPermission())) {
                return false;
            }

            logger.trace("The API [{}] is allowed for the role {} by the permission [{}].", apiName, role, permission.getRule().toString());
            return true;
        }

        return annotationRoleBasedApisMap.get(role.getRoleType()) != null &&
                annotationRoleBasedApisMap.get(role.getRoleType()).contains(apiName) &&
                !keyPairOverride;
    }

    protected Account getAccountFromId(long accountId) {
        return accountService.getAccount(accountId);
    }

    protected Pair<Role, List<RolePermission>> getRolePermissions(long roleId) {
        final Role accountRole = roleService.findRole(roleId);
        if (accountRole == null || accountRole.getId() < 1L) {
            return new Pair<>(null, null);
        }

        if (accountRole.getRoleType() == RoleType.Admin && accountRole.getId() == RoleType.Admin.getId()) {
            return new Pair<>(accountRole, null);
        }

        return new Pair<>(accountRole, roleService.findAllPermissionsBy(accountRole.getId()));
    }

    protected void invalidateRolePermissionsCache(long roleId) {
        if (cachePeriod > 0) {
            rolePermissionsCache.invalidate(roleId);
        }
    }

    protected Pair<Role, List<RolePermission>> getRolePermissionsUsingCache(long roleId) {
        if (cachePeriod > 0) {
            return rolePermissionsCache.get(roleId);
        }
        return getRolePermissions(roleId);
    }

    protected Account getAccountFromIdUsingCache(long accountId) {
        if (cachePeriod > 0) {
            return accountCache.get(accountId);
        }
        return getAccountFromId(accountId);
    }

    @Override
    public boolean checkAccess(User user, String commandName, ApiKeyPair keyPair, ApiKeyPairPermission... apiKeyPairPermissions) throws PermissionDeniedException {
        if (!isEnabled()) {
            return true;
        }
        Account account = getAccountFromIdUsingCache(user.getAccountId());
        if (account == null) {
            throw new PermissionDeniedException(String.format("Account for user with ID [%s] cannot be found", user.getUuid()));
        }

        return checkAccess(account, commandName, keyPair, apiKeyPairPermissions);
    }

    @Override
    public boolean checkAccess(Account account, String commandName, ApiKeyPair keyPair, ApiKeyPairPermission ... apiKeyPairPermissions) {
        Pair<Role, List<RolePermission>> roleAndPermissions = getRolePermissionsUsingCache(account.getRoleId());
        final Role accountRole = roleAndPermissions.first();
        if (accountRole == null) {
            throw new PermissionDeniedException(String.format("The account [%s] has role null or unknown.", account));
        }

        if (accountRole.getRoleType() == RoleType.Admin && accountRole.getId() == RoleType.Admin.getId() && apiKeyPairPermissions.length == 0) {
            logger.info("Account [{}] is Root Admin and there aren't any API key pair permissions involved, thus, all APIs are allowed.", account);
            return true;
        }

        boolean keyPairHasExplicitPermissions = keyPair != null && !accountService.getAllExplicitKeyPairPermissions(keyPair.getId()).isEmpty();
        boolean considerKeyPairPermissions = apiKeyPairPermissions.length > 0 || keyPairHasExplicitPermissions;
        List<RolePermissionEntity> allRules = considerKeyPairPermissions ? Arrays.asList(apiKeyPairPermissions) : new ArrayList<>(roleAndPermissions.second());
        if (checkApiPermissionByRole(accountRole, commandName, allRules, considerKeyPairPermissions)) {
            return true;
        }

        throw new UnavailableCommandException(String.format("The API [%s] does not exist or is not available for the account %s.", commandName, account.getAccountName()));
    }

    @Override
    public List<RolePermissionEntity> getImplicitRolePermissions(RoleType roleType) {
        return annotationRoleBasedApisMap.get(roleType)
                .stream()
                .map(implicitApi -> new RolePermissionBaseVO(implicitApi, Permission.ALLOW))
                .collect(Collectors.toList());
    }

    /**
     * Only one strategy should be used between StaticRoleBasedAPIAccessChecker and DynamicRoleBasedAPIAccessChecker
     * Default behavior is to use the Dynamic version. The StaticRoleBasedAPIAccessChecker is the legacy version.
     * If roleService is enabled, then it uses the DynamicRoleBasedAPIAccessChecker, otherwise, it will use the
     * StaticRoleBasedAPIAccessChecker.
     */
    @Override
    public boolean isEnabled() {
        if (!roleService.isEnabled()) {
            logger.trace("RoleService is disabled. We will not use DynamicRoleBasedAPIAccessChecker.");
        }
        return roleService.isEnabled();
    }

    public void addApiToRoleBasedAnnotationsMap(final RoleType roleType, final String commandName) {
        if (roleType == null || StringUtils.isEmpty(commandName)) {
            return;
        }
        final Set<String> commands = annotationRoleBasedApisMap.get(roleType);
        if (commands != null && !commands.contains(commandName)) {
            commands.add(commandName);
        }
    }

    @Override
    public boolean configure(String name, Map<String, Object> params) throws ConfigurationException {
        super.configure(name, params);
        cachePeriod = Math.max(0, RoleService.DynamicApiCheckerCachePeriod.value());
        accountCache = new LazyCache<>(32, cachePeriod, this::getAccountFromId);
        rolePermissionsCache = new LazyCache<>(32, cachePeriod, this::getRolePermissions);
        return true;
    }

    @Override
    public boolean start() {
        for (PluggableService service : services) {
            for (Class<?> clz : service.getCommands()) {
                APICommand command = clz.getAnnotation(APICommand.class);
                for (RoleType role : command.authorized()) {
                    addApiToRoleBasedAnnotationsMap(role, command.name());
                }
            }
        }
        return super.start();
    }

    public List<PluggableService> getServices() {
        return services;
    }

    @Inject
    public void setServices(List<PluggableService> services) {
        this.services = services;
    }

}
