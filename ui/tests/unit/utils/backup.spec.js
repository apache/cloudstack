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
import offerings from '@/config/section/offering'
import { loadBackupRepositoryNames } from '@/utils/backup'

jest.mock('@/store', () => ({}))
jest.mock('@/api', () => ({ getAPI: jest.fn() }))

describe('Backup offering repositories', () => {
  beforeEach(() => {
    getAPI.mockReset()
  })

  it('offers the repository column only to users who can list repositories', () => {
    const config = offerings.children.find(section => section.name === 'backupoffering')
    const repository = { field: 'backuprepositoryname', customTitle: 'backup.repository' }
    expect(config.columns({ apis: { listBackupRepositories: {} } })).toContainEqual(repository)
    expect(config.columns({ apis: {} })).not.toContainEqual(repository)
    expect(config.details).toContainEqual(repository)
    expect(config.details).toContain('externalid')
  })

  it('matches several offerings by repository UUID in one lookup and retains external IDs', async () => {
    const offerings = [
      { provider: 'nas', externalid: 'repo-b' },
      { provider: 'nas', externalid: 'repo-a' },
      { provider: 'nas', externalid: 'repo-b' },
      { provider: 'veeam', externalid: 'repo-a' }
    ]
    getAPI.mockResolvedValue({
      listbackuprepositoriesresponse: {
        backuprepository: [
          { id: 'repo-a', name: 'Primary' },
          { id: 'repo-b', name: 'Secondary' }
        ]
      }
    })

    await loadBackupRepositoryNames(offerings)

    expect(getAPI).toHaveBeenCalledTimes(1)
    expect(getAPI).toHaveBeenCalledWith('listBackupRepositories', { pagesize: -1 })
    expect(offerings.map(item => item.backuprepositoryname)).toEqual(['Secondary', 'Primary', 'Secondary', undefined])
    expect(offerings[0].externalid).toBe('repo-b')
  })

  it('skips the lookup if there are no repository-backed offerings', async () => {
    await loadBackupRepositoryNames([])
    await loadBackupRepositoryNames([{ provider: 'nas' }, { provider: 'veeam', externalid: 'job' }])
    expect(getAPI).not.toHaveBeenCalled()
  })

  it('leaves an unknown repository unresolved', async () => {
    const offering = { provider: 'nas', externalid: 'removed' }
    getAPI.mockResolvedValue({ listbackuprepositoriesresponse: { count: 0 } })
    await loadBackupRepositoryNames([offering])
    expect(offering).toEqual({ provider: 'nas', externalid: 'removed' })
  })

  it('keeps the offering usable if the repository lookup fails', async () => {
    const offering = { provider: 'nas', externalid: 'repo' }
    getAPI.mockRejectedValue(new Error('unavailable'))
    await loadBackupRepositoryNames([offering])
    expect(offering).toEqual({ provider: 'nas', externalid: 'repo' })
  })
})
