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

import { getAPI } from '@/api'

export async function loadBackupRepositoryNames (offerings) {
  const nasOfferings = offerings.filter(offering => offering.provider === 'nas' && offering.externalid)
  if (!nasOfferings.length) {
    return
  }

  let response
  try {
    response = await getAPI('listBackupRepositories', { pagesize: -1 })
  } catch (error) {
    // The offering and its external ID remain usable if the optional lookup fails.
    return
  }

  const repositories = response?.listbackuprepositoriesresponse?.backuprepository || []
  const names = new Map(repositories.map(repository => [repository.id, repository.name]))
  for (const offering of nasOfferings) {
    const name = names.get(offering.externalid)
    if (name) {
      offering.backuprepositoryname = name
    }
  }
}
