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
-- Schema upgrade cleanup from 4.23.0.0 to 24.0.0
--;

-- Remove leftovers from awsapi
CALL `cloud`.`IDEMPOTENT_DROP_FOREIGN_KEY`('cloud.account', 'fk_account__default_zone_id');
CALL `cloud`.`IDEMPOTENT_DROP_COLUMN`('cloud.account', 'default_zone_id');
CALL `cloud`.`IDEMPOTENT_DROP_COLUMN`('cloud_usage.account', 'default_zone_id');

DELETE FROM `cloud`.`configuration` WHERE name='enable.ec2.api';
DELETE FROM `cloud`.`configuration` WHERE name='enable.s3.api';

--- Change accounts `type` column from integer to string
ALTER TABLE `cloud`.`account` MODIFY COLUMN `type` varchar(100) NOT NULL;
ALTER TABLE `cloud`.`ldap_trust_map` MODIFY COLUMN `account_type` varchar(100) NOT NULL;
ALTER TABLE `cloud_usage`.`account` MODIFY COLUMN `type` varchar(100) NOT NULL;

UPDATE `cloud`.`account` account SET account.`type` = 'NORMAL' WHERE account.`type` = '0';
UPDATE `cloud`.`account` account SET account.`type` = 'ADMIN' WHERE account.`type` = '1';
UPDATE `cloud`.`account` account SET account.`type` = 'DOMAIN_ADMIN' WHERE account.`type` = '2';
UPDATE `cloud`.`account` account SET account.`type` = 'RESOURCE_DOMAIN_ADMIN' WHERE account.`type` = '3';
UPDATE `cloud`.`account` account SET account.`type` = 'READ_ONLY_ADMIN' WHERE account.`type` = '4';
UPDATE `cloud`.`account` account SET account.`type` = 'PROJECT' WHERE account.`type` = '5';

UPDATE `cloud`.`ldap_trust_map` account SET account.`account_type` = 'NORMAL' WHERE account.`type` = '0';
UPDATE `cloud`.`ldap_trust_map` account SET account.`account_type` = 'ADMIN' WHERE account.`type` = '1';
UPDATE `cloud`.`ldap_trust_map` account SET account.`account_type` = 'DOMAIN_ADMIN' WHERE account.`type` = '2';
UPDATE `cloud`.`ldap_trust_map` account SET account.`account_type` = 'RESOURCE_DOMAIN_ADMIN' WHERE account.`type` = '3';
UPDATE `cloud`.`ldap_trust_map` account SET account.`account_type` = 'READ_ONLY_ADMIN' WHERE account.`type` = '4';
UPDATE `cloud`.`ldap_trust_map` account SET account.`account_type` = 'PROJECT' WHERE account.`type` = '5';

UPDATE `cloud_usage`.`account` account SET account.`type` = 'NORMAL' WHERE account.`type` = '0';
UPDATE `cloud_usage`.`account` account SET account.`type` = 'ADMIN' WHERE account.`type` = '1';
UPDATE `cloud_usage`.`account` account SET account.`type` = 'DOMAIN_ADMIN' WHERE account.`type` = '2';
UPDATE `cloud_usage`.`account` account SET account.`type` = 'RESOURCE_DOMAIN_ADMIN' WHERE account.`type` = '3';
UPDATE `cloud_usage`.`account` account SET account.`type` = 'READ_ONLY_ADMIN' WHERE account.`type` = '4';
UPDATE `cloud_usage`.`account` account SET account.`type` = 'PROJECT' WHERE account.`type` = '5';
