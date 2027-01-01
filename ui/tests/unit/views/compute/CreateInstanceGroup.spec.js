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

import { postAPI } from '@/api'
import CreateInstanceGroup from '@/views/compute/CreateInstanceGroup'

jest.mock('@/api', () => ({ postAPI: jest.fn() }))
jest.mock('@/components/widgets/TooltipLabel', () => ({}))
jest.mock('@/views/compute/wizard/OwnershipSelection', () => ({}))

const contextFor = (role = 'Admin', project = {}, apis = { listDomains: {}, listAccounts: {} }) => {
  const context = {
    ...CreateInstanceGroup.methods,
    $store: { getters: { userInfo: { roletype: role }, project, apis } },
    $refs: {
      groupForm: { validate: jest.fn().mockResolvedValue({ name: 'web' }) },
      ownership: { selectedDomain: 'domain-1', loading: false }
    },
    $message: { success: jest.fn(), error: jest.fn() },
    $t: key => key,
    $notifyError: jest.fn(),
    $emit: jest.fn()
  }
  context.canChooseOwner = CreateInstanceGroup.computed.canChooseOwner.call(context)
  context.setOwner({ selectedDomain: 'domain-1', selectedAccount: 'team' })
  return context
}

describe('CreateInstanceGroup', () => {
  beforeEach(() => {
    postAPI.mockReset()
  })

  it.each(['Admin', 'DomainAdmin'])('creates the group for the selected account as %s', async role => {
    const context = contextFor(role)
    await context.handleSubmit()
    expect(postAPI).toHaveBeenCalledWith('createInstanceGroup', {
      name: 'web', domainid: 'domain-1', account: 'team'
    })
    expect(context.$emit).toHaveBeenCalledWith('refresh-data')
    expect(context.$emit).toHaveBeenCalledWith('close-action')
  })

  it.each([
    ['User', {}, { listDomains: {}, listAccounts: {} }],
    ['Admin', { id: 'project-1' }, { listDomains: {}, listAccounts: {} }],
    ['Admin', {}, { listDomains: {} }],
    ['DomainAdmin', {}, { listAccounts: {} }]
  ])('preserves the default owner for %s in project %j with APIs %j', async (role, project, apis) => {
    const context = contextFor(role, project, apis)
    await context.handleSubmit()
    expect(postAPI).toHaveBeenCalledWith('createInstanceGroup', { name: 'web' })
  })

  it('blocks stale selections while switching domains and after a failed account lookup', async () => {
    const context = contextFor()
    context.$refs.ownership.loading = true
    await context.handleSubmit()
    context.$refs.ownership.loading = false
    context.$refs.ownership.selectedDomain = 'domain-2'
    await context.handleSubmit()
    expect(postAPI).not.toHaveBeenCalled()

    context.setOwner({ selectedDomain: 'domain-2', selectedAccount: 'other' })
    await context.handleSubmit()
    expect(postAPI).toHaveBeenCalledWith('createInstanceGroup', {
      name: 'web', domainid: 'domain-2', account: 'other'
    })
  })

  it('does not fall back to the caller when a domain has no accounts', async () => {
    const context = contextFor()
    context.setOwner({ selectedDomain: 'domain-1' })
    await context.handleSubmit()
    expect(postAPI).not.toHaveBeenCalled()
    expect(context.$message.error).toHaveBeenCalled()
  })

  it('keeps the form open and allows retry after an API failure', async () => {
    const error = new Error('Duplicate name')
    postAPI.mockRejectedValueOnce(error)
    const context = contextFor()
    await context.handleSubmit()
    expect(context.$notifyError).toHaveBeenCalledWith(error)
    expect(context.$emit).not.toHaveBeenCalled()
    expect(context.loading).toBe(false)
  })

  it('leaves name validation errors on the form without sending an API request', async () => {
    const context = contextFor()
    context.$refs.groupForm.validate.mockRejectedValueOnce({ errorFields: [{ name: 'name' }] })
    await context.handleSubmit()
    expect(postAPI).not.toHaveBeenCalled()
    expect(context.$notifyError).not.toHaveBeenCalled()
    expect(context.loading).toBe(false)
  })

  it('prevents duplicate submissions while validating the name', async () => {
    const context = contextFor()
    await Promise.all([context.handleSubmit(), context.handleSubmit()])
    expect(postAPI).toHaveBeenCalledTimes(1)
  })
})
