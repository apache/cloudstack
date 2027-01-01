-- Licensed to the Apache Software Foundation (ASF) under one
-- or more contributor license agreements.  See the NOTICE file
-- distributed with this work for additional information
-- regarding copyright ownership.  The ASF licenses this file
-- to you under the Apache License, Version 2.0 (the
-- "License"); you may not use this file except in compliance
-- with the License.  You may obtain a copy of the License at
--
--   http://www.apache.org/licenses/LICENSE-2.0
--
-- Unless required by applicable law or agreed to in writing,
-- software distributed under the License is distributed on an
-- "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
-- KIND, either express or implied.  See the License for the
-- specific language governing permissions and limitations
-- under the License.

--;
-- Schema upgrade from 4.23.0.0 to 24.0.0
--;

------------------------------------------------------------------------------------------------
-- Including 4.22.2.0 schema changes (as 4.23 was released before 4.22.2)
------------------------------------------------------------------------------------------------
-- Last backup usage metric published per VM and backup offering
CREATE TABLE IF NOT EXISTS `cloud`.`backup_usage_metric` (
    `id` bigint unsigned NOT NULL auto_increment COMMENT 'id',
    `vm_id` bigint unsigned NOT NULL COMMENT 'VM ID',
    `backup_offering_id` bigint unsigned NOT NULL COMMENT 'Backup offering ID',
    `size` bigint unsigned NOT NULL COMMENT 'Backup size last published',
    `protected_size` bigint unsigned NOT NULL COMMENT 'Protected size last published',
    `updated` datetime NOT NULL COMMENT 'Date the metric was last published',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_backup_usage_metric__vm_id__backup_offering_id` (`vm_id`, `backup_offering_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;

-- Widen the unique key on cloud_usage.usage_volume to include vm_id, so the cumulative and
-- per-VM volume usage records introduced in 4.22.1 can coexist. See #13399.
CALL `cloud_usage`.`IDEMPOTENT_DROP_INDEX`('id', 'cloud_usage.usage_volume');
CALL `cloud_usage`.`IDEMPOTENT_ADD_UNIQUE_INDEX`('cloud_usage.usage_volume', 'id', '(volume_id ASC, created ASC, vm_id ASC)');

-- Reclaim VNETs belonging to Netris deleted networks
UPDATE op_dc_vnet_alloc a
    JOIN networks n ON n.broadcast_uri = CONCAT('netris://', a.vnet)
    SET a.account_id = NULL,
        a.reservation_id = NULL,
        a.taken = NULL
WHERE n.removed IS NOT NULL;

-- Scope routed network/VPC subnets to a zone, so that the same CIDR can be used in more than one zone. See #14419.
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.ip4_guest_subnet_network_map', 'data_center_id', 'bigint unsigned DEFAULT NULL COMMENT "zone it belongs to"');

UPDATE `cloud`.`ip4_guest_subnet_network_map` m
    JOIN `cloud`.`dc_ip4_guest_subnets` p ON p.id = m.parent_id
    SET m.data_center_id = p.data_center_id
WHERE m.data_center_id IS NULL;

UPDATE `cloud`.`ip4_guest_subnet_network_map` m
    JOIN `cloud`.`vpc` v ON v.id = m.vpc_id
    SET m.data_center_id = v.zone_id
WHERE m.data_center_id IS NULL;

UPDATE `cloud`.`ip4_guest_subnet_network_map` m
    JOIN `cloud`.`networks` n ON n.id = m.network_id
    SET m.data_center_id = n.data_center_id
WHERE m.data_center_id IS NULL;

CALL `cloud`.`IDEMPOTENT_DROP_FOREIGN_KEY`('cloud.ip4_guest_subnet_network_map', 'fk_ip4_guest_subnet_network_map__data_center_id');
CALL `cloud`.`IDEMPOTENT_ADD_FOREIGN_KEY`('cloud.ip4_guest_subnet_network_map', 'fk_ip4_guest_subnet_network_map__data_center_id', '(`data_center_id`)', '`data_center`(`id`)');

--- Add existing cross zone templates to the missing edge zones
INSERT INTO cloud.template_zone_ref (zone_id, template_id, created, last_updated)
SELECT dc.id, vt.id, NOW(), NOW()
FROM cloud.data_center dc
JOIN cloud.vm_template vt ON vt.cross_zones = 1 AND vt.removed IS NULL
WHERE dc.type = 'Edge' AND dc.removed IS NULL
  AND NOT EXISTS (SELECT 1 FROM cloud.template_zone_ref tzr
                  WHERE tzr.zone_id = dc.id AND tzr.template_id = vt.id AND tzr.removed IS NULL);

--- Recalculate the allocated size in bytes for each Object Storage provider
UPDATE `cloud`.`object_store`
JOIN (
    SELECT object_store_id, SUM(quota) * 1024 * 1024 * 1024 AS total_quota
    FROM `cloud`.`bucket`
    WHERE removed IS NULL
    GROUP BY object_store_id
) buckets_quota_sum_view ON `object_store`.id = buckets_quota_sum_view.object_store_id
SET `object_store`.allocated_size = buckets_quota_sum_view.total_quota;

-- Widen vm_template.url to match the url parameter of registerTemplate/registerIso and the VO (2048), like the
-- sibling url columns. A URL of 1025 to 2048 characters, such as an S3 presigned URL, failed on insert. See #14715.
ALTER TABLE `cloud`.`vm_template` MODIFY COLUMN `url` VARCHAR(2048) DEFAULT NULL COMMENT 'the url where the template exists externally';
------------------------------------------------------------------------------------------------

ALTER TABLE `cloud`.`nics` ADD COLUMN `network_rate` int DEFAULT NULL COMMENT 'effective network rate in Mb/s for this NIC, -1 means unlimited';

ALTER TABLE `cloud`.`vpc_offerings` ADD COLUMN `public_nw_rate` int DEFAULT NULL COMMENT 'public gateway (internet-facing) network rate throttle mbits/s';

-- VMware CBT warm migration session state
CREATE TABLE IF NOT EXISTS `cloud`.`vmware_cbt_migration` (
    `id` bigint unsigned NOT NULL auto_increment COMMENT 'id',
    `uuid` varchar(40) NOT NULL COMMENT 'UUID',
    `zone_id` bigint unsigned NOT NULL COMMENT 'Zone ID',
    `account_id` bigint unsigned NOT NULL COMMENT 'Account ID',
    `user_id` bigint unsigned NOT NULL COMMENT 'User ID',
    `vm_id` bigint unsigned COMMENT 'Imported VM ID after cutover',
    `existing_vcenter_id` bigint unsigned COMMENT 'Linked VMware datacenter ID when the source vCenter is registered',
    `source_username` varchar(255) COMMENT 'Stored source vCenter username for external VMware CBT migrations',
    `source_password` varchar(1024) COMMENT 'Encrypted stored source vCenter password for external VMware CBT migrations',
    `destination_cluster_id` bigint unsigned NOT NULL COMMENT 'Destination KVM cluster ID',
    `convert_host_id` bigint unsigned COMMENT 'KVM host used for conversion and synchronization',
    `storage_pool_id` bigint unsigned COMMENT 'Destination primary storage pool ID',
    `display_name` varchar(255) COMMENT 'Target VM display name',
    `host_name` varchar(255) COMMENT 'Target VM host name',
    `template_id` bigint unsigned COMMENT 'Template ID for CloudStack VM import',
    `service_offering_id` bigint unsigned COMMENT 'Service offering ID for CloudStack VM import',
    `guest_os_id` bigint unsigned COMMENT 'Guest OS ID for CloudStack VM import',
    `data_disk_offering_map` text COMMENT 'JSON data disk to disk offering ID map for CloudStack VM import',
    `nic_network_map` text COMMENT 'JSON NIC to network ID map for CloudStack VM import',
    `nic_ip_address_map` text COMMENT 'JSON NIC to IPv4 address map for CloudStack VM import',
    `import_details` text COMMENT 'JSON details map for CloudStack VM import',
    `forced` tinyint(1) NOT NULL DEFAULT 0 COMMENT 'Whether duplicate NIC MAC addresses are allowed during CloudStack VM import',
    `vcenter` varchar(255) COMMENT 'Source vCenter',
    `datacenter` varchar(255) COMMENT 'Source vCenter datacenter name',
    `source_host` varchar(255) COMMENT 'Source VMware host name or IP',
    `source_cluster` varchar(255) COMMENT 'Source VMware cluster name',
    `source_vm_name` varchar(255) NOT NULL COMMENT 'Source VM name on vCenter',
    `vddk_lib_dir` varchar(1024) COMMENT 'Optional VDDK library directory override',
    `vddk_transports` varchar(255) COMMENT 'Optional VDDK transport list override',
    `vddk_thumbprint` varchar(255) COMMENT 'Optional vCenter TLS thumbprint for VDDK connections',
    `state` varchar(32) NOT NULL COMMENT 'Migration state',
    `current_step` varchar(255) COMMENT 'Current migration step',
    `last_error` varchar(1024) COMMENT 'Last error message',
    `completed_cycles` int unsigned NOT NULL DEFAULT 0 COMMENT 'Completed CBT delta cycles',
    `quiet_cycles` int unsigned NOT NULL DEFAULT 0 COMMENT 'Consecutive quiet CBT delta cycles',
    `total_changed_bytes` bigint unsigned NOT NULL DEFAULT 0 COMMENT 'Total changed bytes copied across delta cycles',
    `last_changed_bytes` bigint unsigned COMMENT 'Changed bytes copied in the latest delta cycle',
    `last_dirty_rate` bigint unsigned COMMENT 'Changed bytes per second in the latest delta cycle',
    `created` datetime NOT NULL COMMENT 'date created',
    `updated` datetime COMMENT 'date updated if not null',
    `removed` datetime COMMENT 'date removed if not null',
    PRIMARY KEY (`id`),
    CONSTRAINT `fk_vmware_cbt_migration__zone_id` FOREIGN KEY (`zone_id`) REFERENCES `data_center`(`id`) ON DELETE CASCADE,
    CONSTRAINT `fk_vmware_cbt_migration__account_id` FOREIGN KEY (`account_id`) REFERENCES `account`(`id`) ON DELETE CASCADE,
    CONSTRAINT `fk_vmware_cbt_migration__user_id` FOREIGN KEY (`user_id`) REFERENCES `user`(`id`) ON DELETE CASCADE,
    CONSTRAINT `fk_vmware_cbt_migration__vm_id` FOREIGN KEY (`vm_id`) REFERENCES `vm_instance`(`id`) ON DELETE SET NULL,
    CONSTRAINT `fk_vmware_cbt_migration__existing_vcenter_id` FOREIGN KEY (`existing_vcenter_id`) REFERENCES `vmware_data_center`(`id`) ON DELETE SET NULL,
    CONSTRAINT `fk_vmware_cbt_migration__destination_cluster_id` FOREIGN KEY (`destination_cluster_id`) REFERENCES `cluster`(`id`) ON DELETE CASCADE,
    CONSTRAINT `fk_vmware_cbt_migration__convert_host_id` FOREIGN KEY (`convert_host_id`) REFERENCES `host`(`id`) ON DELETE SET NULL,
    CONSTRAINT `fk_vmware_cbt_migration__storage_pool_id` FOREIGN KEY (`storage_pool_id`) REFERENCES `storage_pool`(`id`) ON DELETE SET NULL,
    INDEX `i_vmware_cbt_migration__zone_id` (`zone_id`),
    INDEX `i_vmware_cbt_migration__state` (`state`),
    INDEX `i_vmware_cbt_migration__source_vm_name` (`source_vm_name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;

CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.vmware_cbt_migration', 'host_name', 'varchar(255) COMMENT "Target VM host name"');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.vmware_cbt_migration', 'source_username', 'varchar(255) COMMENT "Stored source vCenter username for external VMware CBT migrations"');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.vmware_cbt_migration', 'source_password', 'varchar(1024) COMMENT "Encrypted stored source vCenter password for external VMware CBT migrations"');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.vmware_cbt_migration', 'template_id', 'bigint unsigned COMMENT "Template ID for CloudStack VM import"');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.vmware_cbt_migration', 'service_offering_id', 'bigint unsigned COMMENT "Service offering ID for CloudStack VM import"');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.vmware_cbt_migration', 'guest_os_id', 'bigint unsigned COMMENT "Guest OS ID for CloudStack VM import"');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.vmware_cbt_migration', 'data_disk_offering_map', 'text COMMENT "JSON data disk to disk offering ID map for CloudStack VM import"');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.vmware_cbt_migration', 'nic_network_map', 'text COMMENT "JSON NIC to network ID map for CloudStack VM import"');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.vmware_cbt_migration', 'nic_ip_address_map', 'text COMMENT "JSON NIC to IPv4 address map for CloudStack VM import"');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.vmware_cbt_migration', 'import_details', 'text COMMENT "JSON details map for CloudStack VM import"');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.vmware_cbt_migration', 'forced', 'tinyint(1) NOT NULL DEFAULT 0 COMMENT "Whether duplicate NIC MAC addresses are allowed during CloudStack VM import"');

INSERT INTO `cloud`.`configuration` (`category`, `instance`, `component`, `name`, `value`, `description`, `default_value`, `updated`, `scope`, `is_dynamic`)
VALUES ('Advanced', 'DEFAULT', 'VmwareCbtMigrationManagerImpl', 'vmware.cbt.allow.non.inplace.finalization', 'false',
        'If true, VMware CBT cutover may fall back to regular virt-v2v finalization for qcow2 file targets when true in-place finalization is unavailable. The fallback stages temporary data on the selected primary storage and requires additional free space.',
        'false', NOW(), 1, 1)
ON DUPLICATE KEY UPDATE `category` = VALUES(`category`), `component` = VALUES(`component`),
    `description` = VALUES(`description`), `default_value` = VALUES(`default_value`),
    `updated` = NOW(), `scope` = VALUES(`scope`), `is_dynamic` = VALUES(`is_dynamic`);

INSERT INTO `cloud`.`configuration` (`category`, `instance`, `component`, `name`, `value`, `description`, `default_value`, `updated`, `scope`, `is_dynamic`)
VALUES ('Advanced', 'DEFAULT', 'VmwareCbtMigrationManagerImpl', 'vmware.cbt.migration.agent.command.timeout', '86400',
        'Timeout in seconds for long-running VMware CBT data-plane commands dispatched to the KVM agent, including initial full sync, delta sync, final delta sync, and cutover finalization.',
        '86400', NOW(), 1, 1)
ON DUPLICATE KEY UPDATE `category` = VALUES(`category`), `component` = VALUES(`component`),
    `description` = VALUES(`description`), `default_value` = VALUES(`default_value`),
    `updated` = NOW(), `scope` = VALUES(`scope`), `is_dynamic` = VALUES(`is_dynamic`);

CREATE TABLE IF NOT EXISTS `cloud`.`vmware_cbt_migration_disk` (
    `id` bigint unsigned NOT NULL auto_increment COMMENT 'id',
    `uuid` varchar(40) NOT NULL COMMENT 'UUID',
    `migration_id` bigint unsigned NOT NULL COMMENT 'VMware CBT migration ID',
    `source_disk_id` varchar(255) COMMENT 'Source VMware disk key or label',
    `source_disk_device_key` int COMMENT 'Source VMware virtual disk device key for QueryChangedDiskAreas',
    `source_disk_path` varchar(1024) COMMENT 'Source VMware disk path',
    `datastore_name` varchar(255) COMMENT 'Source VMware datastore name',
    `capacity_bytes` bigint unsigned COMMENT 'Source disk capacity in bytes',
    `target_path` varchar(1024) COMMENT 'Target KVM disk path',
    `target_format` varchar(32) COMMENT 'Target KVM disk format',
    `change_id` varchar(255) COMMENT 'Latest VMware CBT change ID',
    `snapshot_moref` varchar(255) COMMENT 'Latest VMware snapshot managed object reference',
    `state` varchar(32) NOT NULL COMMENT 'Disk synchronization state',
    `created` datetime NOT NULL COMMENT 'date created',
    `updated` datetime COMMENT 'date updated if not null',
    `removed` datetime COMMENT 'date removed if not null',
    PRIMARY KEY (`id`),
    CONSTRAINT `fk_vmware_cbt_migration_disk__migration_id` FOREIGN KEY (`migration_id`) REFERENCES `vmware_cbt_migration`(`id`) ON DELETE CASCADE,
    INDEX `i_vmware_cbt_migration_disk__migration_id` (`migration_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;

CREATE TABLE IF NOT EXISTS `cloud`.`vmware_cbt_migration_cycle` (
    `id` bigint unsigned NOT NULL auto_increment COMMENT 'id',
    `uuid` varchar(40) NOT NULL COMMENT 'UUID',
    `migration_id` bigint unsigned NOT NULL COMMENT 'VMware CBT migration ID',
    `cycle_number` int unsigned NOT NULL COMMENT 'CBT delta cycle number',
    `snapshot_moref` varchar(255) COMMENT 'VMware snapshot managed object reference used for the cycle',
    `changed_bytes` bigint unsigned COMMENT 'Changed bytes copied in this cycle',
    `dirty_rate` bigint unsigned COMMENT 'Changed bytes per second in this cycle',
    `duration` bigint unsigned COMMENT 'Cycle duration in milliseconds',
    `state` varchar(32) NOT NULL COMMENT 'CBT delta cycle state',
    `description` varchar(1024) COMMENT 'Cycle description or error message',
    `created` datetime NOT NULL COMMENT 'date created',
    `updated` datetime COMMENT 'date updated if not null',
    `removed` datetime COMMENT 'date removed if not null',
    PRIMARY KEY (`id`),
    CONSTRAINT `fk_vmware_cbt_migration_cycle__migration_id` FOREIGN KEY (`migration_id`) REFERENCES `vmware_cbt_migration`(`id`) ON DELETE CASCADE,
    UNIQUE KEY `uc_vmware_cbt_migration_cycle__migration_id__cycle_number` (`migration_id`, `cycle_number`),
    INDEX `i_vmware_cbt_migration_cycle__migration_id` (`migration_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;

-- InstanceBootGroup: ordered boot sequencing for VMs and InstanceGroups
CREATE TABLE IF NOT EXISTS `cloud`.`instance_boot_group` (
    `id`          bigint unsigned NOT NULL UNIQUE AUTO_INCREMENT,
    `uuid`        varchar(40)     NOT NULL,
    `name`        varchar(255)    NOT NULL,
    `description` varchar(4096)   DEFAULT NULL,
    `account_id`  bigint unsigned NOT NULL COMMENT 'owner; foreign key to account table',
    `domain_id`   bigint unsigned NOT NULL,
    `created`     datetime        NOT NULL,
    `removed`     datetime        DEFAULT NULL COMMENT 'date the group was soft-deleted',
    PRIMARY KEY (`id`),
    CONSTRAINT `uc_instance_boot_group__uuid`       UNIQUE (`uuid`),
    CONSTRAINT `fk_instance_boot_group__account_id` FOREIGN KEY (`account_id`) REFERENCES `account` (`id`),
    CONSTRAINT `fk_instance_boot_group__domain_id`  FOREIGN KEY (`domain_id`)  REFERENCES `domain`  (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS `cloud`.`instance_boot_group_member` (
    `id`            bigint unsigned NOT NULL AUTO_INCREMENT,
    `uuid`          varchar(40)     NOT NULL,
    `boot_group_id` bigint unsigned NOT NULL,
    `member_type`   varchar(32)     NOT NULL COMMENT 'VirtualMachine or InstanceGroup',
    `member_id`     bigint unsigned NOT NULL,
    `boot_order`    int             NOT NULL DEFAULT 0,
    `created`       datetime        NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `uc_instance_boot_group_member__uuid`    UNIQUE (`uuid`),
    CONSTRAINT `uq_instance_boot_group_member__member`  UNIQUE (`member_type`, `member_id`),
    CONSTRAINT `fk_instance_boot_group_member__group_id` FOREIGN KEY (`boot_group_id`) REFERENCES `instance_boot_group` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- InstanceBootGroupReadinessRule: a readiness rule always belongs to exactly one boot group and
-- references either a VirtualMachine or InstanceGroup item within it
CREATE TABLE IF NOT EXISTS `cloud`.`instance_boot_group_readiness_rule` (
    `id`            bigint unsigned NOT NULL UNIQUE AUTO_INCREMENT,
    `uuid`          varchar(40)     NOT NULL,
    `name`          varchar(255)    NOT NULL,
    `boot_group_id` bigint unsigned NOT NULL,
    `item_type`     varchar(32)     NOT NULL COMMENT 'VirtualMachine or InstanceGroup',
    `item_id`       bigint unsigned NOT NULL,
    `rule_type`     varchar(64)     NOT NULL,
    `enabled`       tinyint(1)      NOT NULL DEFAULT 1,
    `created`       datetime        NOT NULL,
    `removed`       datetime        DEFAULT NULL COMMENT 'date the rule was soft-deleted',
    PRIMARY KEY (`id`),
    CONSTRAINT `uc_instance_boot_group_readiness_rule__uuid`     UNIQUE (`uuid`),
    CONSTRAINT `fk_instance_boot_group_readiness_rule__group_id` FOREIGN KEY (`boot_group_id`) REFERENCES `instance_boot_group` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Generic key/value config for a readiness rule (port/protocol, script content, threshold, ...);
CREATE TABLE IF NOT EXISTS `cloud`.`instance_boot_group_readiness_rule_details` (
    `id`      bigint unsigned NOT NULL AUTO_INCREMENT,
    `rule_id` bigint unsigned NOT NULL,
    `name`    varchar(255)    NOT NULL,
    `value`   text            DEFAULT NULL,
    `display` tinyint(1) NOT NULL DEFAULT 1 COMMENT 'Whether detail be displayed to the end user',
    PRIMARY KEY (`id`),
    CONSTRAINT `fk_instance_boot_group_readiness_rule_details__rule_id` FOREIGN KEY (`rule_id`) REFERENCES `instance_boot_group_readiness_rule` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Last cached evaluation result for a readiness rule, upserted in place (no history, by design).
CREATE TABLE IF NOT EXISTS `cloud`.`instance_boot_group_readiness_check_result` (
    `id`         bigint unsigned NOT NULL AUTO_INCREMENT,
    `rule_id`    bigint unsigned NOT NULL,
    `vm_id`      bigint unsigned NOT NULL DEFAULT 0,
    `status`     varchar(32)     NOT NULL DEFAULT 'Unknown',
    `message`    varchar(4096)   DEFAULT NULL,
    `checked_on` datetime        DEFAULT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_instance_boot_group_readiness_check_result__rule_vm` (`rule_id`, `vm_id`),
    CONSTRAINT `fk_instance_boot_group_readiness_check_result__rule_id` FOREIGN KEY (`rule_id`) REFERENCES `instance_boot_group_readiness_rule` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS `cloud`.`instance_boot_group_details` (
    `id`            bigint unsigned NOT NULL AUTO_INCREMENT,
    `boot_group_id` bigint unsigned NOT NULL,
    `name`          varchar(255)    NOT NULL,
    `value`         varchar(255)    DEFAULT NULL,
    `display` tinyint(1) NOT NULL DEFAULT 1 COMMENT 'Whether detail be displayed to the end user',
    PRIMARY KEY (`id`),
    CONSTRAINT `fk_instance_boot_group_details__group_id` FOREIGN KEY (`boot_group_id`) REFERENCES `instance_boot_group` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Set the guest OS of the built-in Debian 13 templates to 'Debian GNU/Linux 12 (64-bit)', which is only added by later upgrade scripts and is not available in templates.sql
UPDATE `cloud`.`vm_template` SET `guest_os_id` = (SELECT `id` FROM `cloud`.`guest_os` WHERE `display_name` = 'Debian GNU/Linux 12 (64-bit)' AND `removed` IS NULL LIMIT 1)
    WHERE `id` = 4 AND `unique_name` = 'debian13-x86_64-kvm' AND `type` = 'BUILTIN'
    AND EXISTS (SELECT 1 FROM `cloud`.`guest_os` WHERE `display_name` = 'Debian GNU/Linux 12 (64-bit)' AND `removed` IS NULL);
UPDATE `cloud`.`vm_template` SET `guest_os_id` = (SELECT `id` FROM `cloud`.`guest_os` WHERE `display_name` = 'Debian GNU/Linux 12 (64-bit)' AND `removed` IS NULL LIMIT 1)
    WHERE `id` = 5 AND `unique_name` = 'debian13-x86_64-xen' AND `type` = 'BUILTIN'
    AND EXISTS (SELECT 1 FROM `cloud`.`guest_os` WHERE `display_name` = 'Debian GNU/Linux 12 (64-bit)' AND `removed` IS NULL);
UPDATE `cloud`.`vm_template` SET `guest_os_id` = (SELECT `id` FROM `cloud`.`guest_os` WHERE `display_name` = 'Debian GNU/Linux 12 (64-bit)' AND `removed` IS NULL LIMIT 1)
    WHERE `id` = 7 AND `unique_name` = 'debian13-x86_64-vmware' AND `type` = 'BUILTIN'
    AND EXISTS (SELECT 1 FROM `cloud`.`guest_os` WHERE `display_name` = 'Debian GNU/Linux 12 (64-bit)' AND `removed` IS NULL);

-- Use the NIC and disk controller of the built-in Debian 13 VMware template image (vmxnet3, pvscsi), as the guest kernel has no driver for the default e1000 NIC
INSERT INTO `cloud`.`vm_template_details` (`template_id`, `name`, `value`)
    SELECT `id`, 'nicAdapter', 'Vmxnet3' FROM `cloud`.`vm_template`
    WHERE `id` = 7 AND `unique_name` = 'debian13-x86_64-vmware' AND `type` = 'BUILTIN'
    AND NOT EXISTS (SELECT 1 FROM `cloud`.`vm_template_details` WHERE `template_id` = 7 AND `name` = 'nicAdapter');
INSERT INTO `cloud`.`vm_template_details` (`template_id`, `name`, `value`)
    SELECT `id`, 'rootDiskController', 'pvscsi' FROM `cloud`.`vm_template`
    WHERE `id` = 7 AND `unique_name` = 'debian13-x86_64-vmware' AND `type` = 'BUILTIN'
    AND NOT EXISTS (SELECT 1 FROM `cloud`.`vm_template_details` WHERE `template_id` = 7 AND `name` = 'rootDiskController');

-- Debian 12 (64-bit) XenServer dynamic memory defaults: min 1 GiB, max 1.5 TiB
INSERT INTO `cloud`.`guest_os_details` (`guest_os_id`, `name`, `value`, `display`)
    SELECT `id`, 'xenserver.dynamicMin', '1073741824', 0 FROM `cloud`.`guest_os`
    WHERE `display_name` = 'Debian GNU/Linux 12 (64-bit)'
    AND NOT EXISTS (SELECT 1 FROM `cloud`.`guest_os_details` d JOIN `cloud`.`guest_os` g ON d.`guest_os_id` = g.`id`
        WHERE g.`display_name` = 'Debian GNU/Linux 12 (64-bit)' AND d.`name` = 'xenserver.dynamicMin');
INSERT INTO `cloud`.`guest_os_details` (`guest_os_id`, `name`, `value`, `display`)
    SELECT `id`, 'xenserver.dynamicMax', '1649267441664', 0 FROM `cloud`.`guest_os`
    WHERE `display_name` = 'Debian GNU/Linux 12 (64-bit)'
    AND NOT EXISTS (SELECT 1 FROM `cloud`.`guest_os_details` d JOIN `cloud`.`guest_os` g ON d.`guest_os_id` = g.`id`
        WHERE g.`display_name` = 'Debian GNU/Linux 12 (64-bit)' AND d.`name` = 'xenserver.dynamicMax');
-- resource_alert_rules: stores per-resource or generic metric threshold rules
CREATE TABLE IF NOT EXISTS `cloud`.`resource_alert_rules` (
    `id` bigint unsigned NOT NULL AUTO_INCREMENT,
    `uuid` varchar(255) NOT NULL UNIQUE,
    `name` varchar(255) NOT NULL,
    `resource_type` varchar(64) NOT NULL COMMENT 'VirtualMachine, Volume, Host, StoragePool',
    `resource_id` bigint unsigned DEFAULT NULL COMMENT 'null = applies to all resources of the type in scope',
    `account_id` bigint unsigned NOT NULL,
    `domain_id` bigint unsigned NOT NULL,
    `metric` varchar(64) NOT NULL,
    `condition_operator` varchar(8) NOT NULL COMMENT 'GT, GTE, LT, LTE, EQ',
    `threshold` double NOT NULL,
    `severity` varchar(32) NOT NULL COMMENT 'CRITICAL, HIGH, MEDIUM, LOW',
    `message` varchar(4096) DEFAULT NULL,
    `email` tinyint(1) NOT NULL DEFAULT 0,
    `reset_interval` int unsigned NOT NULL DEFAULT 600 COMMENT 'minimum seconds between repeat firings of this rule',
    `state` varchar(32) NOT NULL DEFAULT 'Enabled' COMMENT 'Enabled or Disabled; disabled rules are not checked',
    `created` datetime DEFAULT NULL,
    `updated` datetime DEFAULT NULL,
    `removed` datetime DEFAULT NULL,
    PRIMARY KEY (`id`),
    INDEX `i_resource_alert_rules__account_id`(`account_id`),
    INDEX `i_resource_alert_rules__domain_id`(`domain_id`),
    INDEX `i_resource_alert_rules__resource_type__resource_id`(`resource_type`, `resource_id`),
    CONSTRAINT `fk_resource_alert_rules__account_id` FOREIGN KEY (`account_id`) REFERENCES `account`(`id`) ON DELETE CASCADE,
    CONSTRAINT `fk_resource_alert_rules__domain_id` FOREIGN KEY (`domain_id`) REFERENCES `domain`(`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- resource_alerts: immutable log of fired alerts
CREATE TABLE IF NOT EXISTS `cloud`.`resource_alerts` (
    `id` bigint unsigned NOT NULL AUTO_INCREMENT,
    `uuid` varchar(255) NOT NULL UNIQUE,
    `alert_rule_id` bigint unsigned NOT NULL,
    `resource_id` bigint unsigned DEFAULT NULL COMMENT 'the specific resource that triggered the alert',
    `metric_type` varchar(64) NOT NULL,
    `metric_value` double NOT NULL,
    `severity` varchar(32) NOT NULL,
    `message` varchar(4096) DEFAULT NULL,
    `alert_timestamp` datetime NOT NULL,
    PRIMARY KEY (`id`),
    INDEX `i_resource_alerts__alert_rule_id__resource_id__alert_timestamp`(`alert_rule_id`, `resource_id`, `alert_timestamp`),
    INDEX `i_resource_alerts__resource_id__alert_timestamp`(`resource_id`, `alert_timestamp`),
    INDEX `i_resource_alerts__alert_timestamp`(`alert_timestamp`),
    CONSTRAINT `fk_resource_alerts__alert_rule_id` FOREIGN KEY (`alert_rule_id`) REFERENCES `resource_alert_rules`(`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- resource_alert_rules_webhook: webhooks a rule delivers its alerts to
CREATE TABLE IF NOT EXISTS `cloud`.`resource_alert_rules_webhook` (
    `id` bigint unsigned NOT NULL AUTO_INCREMENT,
    `resource_alert_rule_id` bigint unsigned NOT NULL,
    `webhook_id` bigint unsigned NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uc_resource_alert_rules_webhook__rule_webhook`(`resource_alert_rule_id`, `webhook_id`),
    CONSTRAINT `fk_resource_alert_rules_webhook__rule_id` FOREIGN KEY (`resource_alert_rule_id`) REFERENCES `resource_alert_rules`(`id`) ON DELETE CASCADE,
    CONSTRAINT `fk_resource_alert_rules_webhook__webhook_id` FOREIGN KEY (`webhook_id`) REFERENCES `webhook`(`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- webhook_delivery: allow deliveries that are not tied to a stored event, such as resource alerts
CALL `cloud`.`IDEMPOTENT_CHANGE_COLUMN`('cloud.webhook_delivery', 'event_id', 'event_id', 'bigint unsigned COMMENT "id of the event"');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.webhook_delivery', 'event_type', 'varchar(255) COMMENT "type of the event when the delivery is not tied to a stored event"');

-- Multi-VLAN trunk nics: a nic may be associated with additional networks beyond its primary nics.network_id.
CREATE TABLE IF NOT EXISTS `cloud`.`nic_network_map` (
                                                         `id` bigint unsigned NOT NULL UNIQUE AUTO_INCREMENT,
                                                         `uuid` varchar(40),
    `nic_id` bigint unsigned NOT NULL COMMENT 'nic this association belongs to',
    `network_id` bigint unsigned NOT NULL COMMENT 'additional network this nic is associated with',
    `ip4_address` char(40) COMMENT 'ip4 address assigned to this nic from this network',
    `ip6_address` char(40) COMMENT 'ip6 address assigned to this nic from this network',
    `created` datetime NOT NULL COMMENT 'date created',
    `removed` datetime COMMENT 'date removed if not null',
    PRIMARY KEY (`id`),
    CONSTRAINT `fk_nic_network_map__nic_id` FOREIGN KEY (`nic_id`) REFERENCES `nics`(`id`) ON DELETE CASCADE,
    CONSTRAINT `fk_nic_network_map__network_id` FOREIGN KEY (`network_id`) REFERENCES `networks`(`id`),
    CONSTRAINT `uc_nic_network_map__uuid` UNIQUE (`uuid`),
    INDEX `i_nic_network_map__nic_id_network_id` (`nic_id`, `network_id`),
    INDEX `i_nic_network_map__nic_id` (`nic_id`),
    INDEX `i_nic_network_map__network_id` (`network_id`),
    INDEX `i_nic_network_map__removed` (`removed`)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8;

CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.nics', 'multi_network', 'tinyint(1) NOT NULL DEFAULT 0 COMMENT "true if this nic has additional network associations in nic_network_map"');

-- Disambiguates usage_network_offering rows when a multi-VLAN trunk nic has more than one associated network
-- sharing the same network offering. NULL for rows created before this column existed - those are never
-- backfilled in bulk, only targeted, single-nic backfill on first conversion to a trunk nic.
CALL `cloud_usage`.`IDEMPOTENT_ADD_COLUMN`('cloud_usage.usage_network_offering', 'network_id', 'bigint(20) unsigned DEFAULT NULL COMMENT "associated network this usage row belongs to"');

CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.disk_offering', 'error_policy', 'VARCHAR(16) DEFAULT ''report'' COMMENT ''disk error policy (report/stop/ignore/enospace) used by KVM hypervisor''');

-- Re-tag NetApp ONTAP iSCSI storage pools to the dedicated 'OntapiSCSI' pool type.
UPDATE  `cloud`.`storage_pool`
SET     `pool_type` = 'OntapiSCSI'
WHERE   `storage_provider_name` = 'NetApp ONTAP'
  AND   `pool_type`              = 'Iscsi';

-- The denormalized copy on every volume that lives on such a pool.
UPDATE  `cloud`.`volumes` v
    JOIN    `cloud`.`storage_pool` sp ON sp.`id` = v.`pool_id`
    SET     v.`pool_type` = 'OntapiSCSI'
WHERE   sp.`storage_provider_name` = 'NetApp ONTAP'
  AND   sp.`pool_type`             IN ('Iscsi', 'OntapiSCSI')
  AND   v.`pool_type`              = 'Iscsi';

-- Volume format realignment.
UPDATE  `cloud`.`volumes` v
    JOIN    `cloud`.`storage_pool` sp ON sp.`id` = v.`pool_id`
    SET     v.`format` = 'RAW'
WHERE   sp.`storage_provider_name` = 'NetApp ONTAP'
  AND   sp.`pool_type`             IN ('Iscsi', 'OntapiSCSI')
  AND   (v.`format` IS NULL OR v.`format` <> 'RAW');


-- Rename persisted FlashArray provider name (plugin getName() changed from 'Flash Array' to 'FlashArray')
UPDATE `cloud`.`storage_pool` SET `storage_provider_name` = 'FlashArray' WHERE `storage_provider_name` = 'Flash Array';

-- Multiqueue for VRs
-- Add 'public_multiqueue_number' and 'private_multiqueue_number' columns to the 'cloud.network_offerings' table
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.network_offerings', 'public_multiqueue_number', 'INT DEFAULT NULL');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.network_offerings', 'private_multiqueue_number', 'INT DEFAULT NULL');
-- Add 'public_multiqueue_number' and 'private_gateway_multiqueue_number' columns to the 'cloud.vpc_offerings' table
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.vpc_offerings', 'public_multiqueue_number', 'INT DEFAULT NULL');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.vpc_offerings', 'private_gateway_multiqueue_number', 'INT DEFAULT NULL');
-- Add description to VPC gateways
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.vpc_gateways', 'description', 'varchar(255) COMMENT "Description of the gateway"');

-- KMS: record the algorithm each key was wrapped with. Keys of the PKCS#11 provider were wrapped with
-- AES/CBC/PKCS5Padding (the column default), keys of the database provider with AES/GCM/NoPadding.
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.kms_wrapped_key', 'wrap_algorithm', 'VARCHAR(64) NOT NULL DEFAULT ''AES/CBC/PKCS5Padding'' COMMENT ''Algorithm the key was wrapped with''');
UPDATE `cloud`.`kms_wrapped_key` w
    JOIN `cloud`.`kms_kek_versions` v ON v.id = w.kek_version_id
    JOIN `cloud`.`kms_hsm_profiles` p ON p.id = v.hsm_profile_id
SET w.wrap_algorithm = 'AES/GCM/NoPadding'
WHERE LOWER(p.protocol) = 'database';

-- KMS: migrateVolumesToKMS wrapped legacy volume passphrases as their base64 text instead of their raw bytes. Flag
-- every existing key for a one-time check by the management server, which repairs the affected ones.
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.kms_wrapped_key', 'format_check_pending', 'TINYINT(1) NOT NULL DEFAULT 0 COMMENT ''1 if the key still has to be checked for a legacy passphrase wrapped as its base64 text''');
UPDATE `cloud`.`kms_wrapped_key` SET format_check_pending = 1;

-- KMS: existing PKCS#11 HSM profiles keep wrapping keys with AES/CBC/PKCS5Padding. New profiles default to
-- AES/GCM/NoPadding.
INSERT INTO `cloud`.`kms_hsm_profile_details` (profile_id, name, value)
    SELECT p.id, 'wrap_algorithm', 'AES/CBC/PKCS5Padding' FROM `cloud`.`kms_hsm_profiles` p
    WHERE LOWER(p.protocol) = 'pkcs11'
      AND NOT EXISTS (SELECT 1 FROM `cloud`.`kms_hsm_profile_details` d WHERE d.profile_id = p.id AND d.name = 'wrap_algorithm');
UPDATE `cloud`.`kms_keys` k
    JOIN `cloud`.`kms_hsm_profiles` p ON p.id = k.hsm_profile_id
SET k.algorithm = 'AES/CBC/PKCS5Padding'
WHERE LOWER(p.protocol) = 'pkcs11';

-- KMS: the database provider doesn't use an HSM
UPDATE `cloud`.`kms_hsm_profiles` SET name = 'Database Provider' WHERE protocol = 'database' AND name = 'HSM Database Provider';

-- KMS: remove legacy passphrases no volume refers to anymore, e.g. those migrateVolumesToKMS left behind
DELETE p FROM `cloud`.`passphrase` p
    LEFT JOIN `cloud`.`volumes` v ON v.passphrase_id = p.id
WHERE v.id IS NULL;

-- Link every action event to the API job that raised it, so a job can be traced to its events
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.event', 'async_job_id', 'BIGINT UNSIGNED DEFAULT NULL COMMENT ''The async job that raised this event'' ');
CALL `cloud`.`IDEMPOTENT_ADD_KEY`('i_event__async_job_id', 'cloud.event', '(`async_job_id`)');

CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.async_job', 'cancel_requested', 'TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT ''Cancel requested flag'' ');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.async_job', 'cancel_delivered', 'TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT ''Set once the cancel stopped or refused a command of the job, on any management server'' ');

-- CKS node groups: pools of worker nodes with their own service offering, template, labels, taints and autoscaling settings.
-- Every CloudManaged cluster has a default node group (is_default = 1) holding the worker nodes of the cluster size,
-- which is created below for the existing clusters.
CREATE TABLE IF NOT EXISTS `cloud`.`kubernetes_cluster_node_group` (
    `id`                  bigint unsigned NOT NULL AUTO_INCREMENT,
    `uuid`                varchar(40)     NOT NULL,
    `cluster_id`          bigint unsigned NOT NULL COMMENT 'kubernetes cluster id',
    `name`                varchar(255)    NOT NULL,
    `is_default`          tinyint(1)      NOT NULL DEFAULT 0 COMMENT 'whether the node group is the default node group of the cluster',
    `state`               varchar(32)     NOT NULL DEFAULT 'Ready' COMMENT 'state of the node group',
    `service_offering_id` bigint unsigned NOT NULL COMMENT 'service offering of the node group nodes',
    `template_id`         bigint unsigned NOT NULL COMMENT 'template of the node group nodes',
    `node_count`          bigint unsigned NOT NULL DEFAULT 0 COMMENT 'number of nodes in the node group',
    `labels`              varchar(4096)   DEFAULT NULL COMMENT 'comma separated key=value Kubernetes node labels',
    `taints`              varchar(4096)   DEFAULT NULL COMMENT 'comma separated key[=value]:effect Kubernetes node taints',
    `autoscaling_enabled` tinyint(1)      NOT NULL DEFAULT 0 COMMENT 'whether the cluster autoscaler manages the size of the node group',
    `min_size`            bigint unsigned DEFAULT NULL COMMENT 'minimum size of the node group when autoscaling is enabled',
    `max_size`            bigint unsigned DEFAULT NULL COMMENT 'maximum size of the node group when autoscaling is enabled',
    `target_node_count`   bigint unsigned DEFAULT NULL COMMENT 'number of nodes the operation in progress may bring the node group to',
    `mgmt_server_id`      bigint unsigned DEFAULT NULL COMMENT 'management server running the operation in progress',
    `template_permission_held` tinyint(1) NOT NULL DEFAULT 0 COMMENT 'whether the operation in progress relies on the launch permission granted to the owner for the template',
    `created`             datetime        NOT NULL,
    `updated`             datetime        DEFAULT NULL COMMENT 'date of the last state change of the node group',
    `removed`             datetime        DEFAULT NULL COMMENT 'date the node group was removed',
    PRIMARY KEY (`id`),
    CONSTRAINT `uc_kubernetes_cluster_node_group__uuid` UNIQUE (`uuid`),
    CONSTRAINT `fk_kubernetes_cluster_node_group__cluster_id` FOREIGN KEY (`cluster_id`) REFERENCES `kubernetes_cluster`(`id`) ON DELETE CASCADE,
    CONSTRAINT `fk_kubernetes_cluster_node_group__service_offering_id` FOREIGN KEY (`service_offering_id`) REFERENCES `service_offering`(`id`),
    CONSTRAINT `fk_kubernetes_cluster_node_group__template_id` FOREIGN KEY (`template_id`) REFERENCES `vm_template`(`id`),
    INDEX `i_kubernetes_cluster_node_group__cluster_id`(`cluster_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.kubernetes_cluster_vm_map', 'node_group_id', 'bigint unsigned DEFAULT NULL COMMENT "node group of the worker node, NULL for the control, etcd and external nodes"');
CALL `cloud`.`IDEMPOTENT_ADD_FOREIGN_KEY`('cloud.kubernetes_cluster_vm_map', 'fk_kubernetes_cluster_vm_map__node_group_id', '(node_group_id)', '`kubernetes_cluster_node_group`(`id`)');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.kubernetes_cluster_vm_map', 'labels', 'varchar(4096) DEFAULT NULL COMMENT "comma separated key=value Kubernetes labels of the node, in addition to the labels of its node group"');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.kubernetes_cluster_vm_map', 'taints', 'varchar(4096) DEFAULT NULL COMMENT "comma separated key[=value]:effect Kubernetes taints of the node, in addition to the taints of its node group"');
CALL `cloud`.`IDEMPOTENT_ADD_COLUMN`('cloud.kubernetes_cluster', 'node_group_node_count', 'bigint unsigned NOT NULL DEFAULT 0 COMMENT "number of worker nodes in the node groups of the cluster other than the default one"');

-- Create the default node group of the existing CloudManaged clusters, with their worker nodes except the external ones
INSERT INTO `cloud`.`kubernetes_cluster_node_group` (`uuid`, `cluster_id`, `name`, `is_default`, `state`, `service_offering_id`, `template_id`,
        `node_count`, `autoscaling_enabled`, `min_size`, `max_size`, `created`, `updated`)
    SELECT UUID(), kc.`id`, 'default', 1, 'Ready', COALESCE(kc.`worker_node_service_offering_id`, kc.`service_offering_id`),
        COALESCE(kc.`worker_node_template_id`, kc.`template_id`),
        IF(EXISTS (SELECT 1 FROM `cloud`.`kubernetes_cluster_vm_map` m WHERE m.`cluster_id` = kc.`id`),
            (SELECT COUNT(*) FROM `cloud`.`kubernetes_cluster_vm_map` m WHERE m.`cluster_id` = kc.`id`
                AND m.`control_node` = 0 AND m.`etcd_node` = 0 AND m.`external_node` = 0),
            kc.`node_count`),
        COALESCE(kc.`autoscaling_enabled`, 0), kc.`minsize`, kc.`maxsize`, UTC_TIMESTAMP(), UTC_TIMESTAMP()
    FROM `cloud`.`kubernetes_cluster` kc
    WHERE kc.`removed` IS NULL AND kc.`cluster_type` = 'CloudManaged' AND kc.`state` NOT IN ('Destroying', 'Destroyed')
        AND COALESCE(kc.`worker_node_service_offering_id`, kc.`service_offering_id`) IS NOT NULL
        AND COALESCE(kc.`worker_node_template_id`, kc.`template_id`) IS NOT NULL
        AND NOT EXISTS (SELECT 1 FROM `cloud`.`kubernetes_cluster_node_group` ng
            WHERE ng.`cluster_id` = kc.`id` AND ng.`is_default` = 1 AND ng.`removed` IS NULL);

-- The management server sets the node group label on the nodes of these clusters, which requires accessing the clusters
INSERT INTO `cloud`.`kubernetes_cluster_details` (`cluster_id`, `name`, `value`, `display`)
    SELECT DISTINCT ng.`cluster_id`, 'defaultNodeGroupLabelPending', 'true', 0
    FROM `cloud`.`kubernetes_cluster_node_group` ng
        JOIN `cloud`.`kubernetes_cluster_vm_map` m ON m.`cluster_id` = ng.`cluster_id`
    WHERE ng.`is_default` = 1 AND ng.`removed` IS NULL AND m.`node_group_id` IS NULL
        AND m.`control_node` = 0 AND m.`etcd_node` = 0 AND m.`external_node` = 0
        AND NOT EXISTS (SELECT 1 FROM `cloud`.`kubernetes_cluster_details` d
            WHERE d.`cluster_id` = ng.`cluster_id` AND d.`name` = 'defaultNodeGroupLabelPending');

UPDATE `cloud`.`kubernetes_cluster_vm_map` m
    JOIN `cloud`.`kubernetes_cluster_node_group` ng ON ng.`cluster_id` = m.`cluster_id` AND ng.`is_default` = 1 AND ng.`removed` IS NULL
SET m.`node_group_id` = ng.`id`
WHERE m.`node_group_id` IS NULL AND m.`control_node` = 0 AND m.`etcd_node` = 0 AND m.`external_node` = 0;

-- Allow the existing Kubernetes service role of the projects to use the node group APIs needed by the cluster autoscaler,
-- with the sort order of the scaleKubernetesCluster rule as the last rule of the role denies all the other APIs
INSERT INTO `cloud`.`role_permissions` (`uuid`, `role_id`, `rule`, `permission`, `sort_order`)
    SELECT UUID(), rp.`role_id`, 'listKubernetesClusterNodeGroups', 'ALLOW', rp.`sort_order`
    FROM `cloud`.`role_permissions` rp
        JOIN `cloud`.`roles` r ON r.`id` = rp.`role_id`
    WHERE r.`name` = 'Project Kubernetes Service Role' AND r.`removed` IS NULL
        AND rp.`rule` = 'scaleKubernetesCluster' AND rp.`permission` = 'ALLOW'
        AND NOT EXISTS (SELECT 1 FROM `cloud`.`role_permissions` e WHERE e.`role_id` = rp.`role_id` AND e.`rule` = 'listKubernetesClusterNodeGroups');
INSERT INTO `cloud`.`role_permissions` (`uuid`, `role_id`, `rule`, `permission`, `sort_order`)
    SELECT UUID(), rp.`role_id`, 'scaleKubernetesClusterNodeGroup', 'ALLOW', rp.`sort_order`
    FROM `cloud`.`role_permissions` rp
        JOIN `cloud`.`roles` r ON r.`id` = rp.`role_id`
    WHERE r.`name` = 'Project Kubernetes Service Role' AND r.`removed` IS NULL
        AND rp.`rule` = 'scaleKubernetesCluster' AND rp.`permission` = 'ALLOW'
        AND NOT EXISTS (SELECT 1 FROM `cloud`.`role_permissions` e WHERE e.`role_id` = rp.`role_id` AND e.`rule` = 'scaleKubernetesClusterNodeGroup');
