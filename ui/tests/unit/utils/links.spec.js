/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

import mockAxios from '../../mock/mockAxios'

jest.mock('axios', () => mockAxios)

jest.mock('@/vue-app', () => ({
  vueProps: {
    $localStorage: {
      get: jest.fn(() => null)
    }
  }
}))

import { validateLinksAsync } from '@/utils/links'

describe('utils/links', () => {
  let router

  beforeEach(() => {
    jest.clearAllMocks()

    router = {
      resolve: jest.fn(() => ({
        matched: [{ redirect: undefined }]
      }))
    }
  })

  it('uses all template filter for admins', async () => {
    mockAxios.mockResolvedValue({
      listtemplatesresponse: {
        template: [{ id: 'template-1' }]
      }
    })

    const result = await validateLinksAsync(
      router,
      false,
      { templateid: 'template-1' },
      true
    )

    expect(result.template).toBe(true)
    expect(mockAxios).toHaveBeenCalledWith(
      expect.objectContaining({
        params: expect.objectContaining({
          command: 'listTemplates',
          templatefilter: 'all',
          id: 'template-1'
        })
      })
    )
  })

  it('uses executable template filter for non-admin users', async () => {
    mockAxios.mockResolvedValue({
      listtemplatesresponse: {
        template: [{ id: 'template-1' }]
      }
    })

    const result = await validateLinksAsync(
      router,
      false,
      { templateid: 'template-1' },
      false
    )

    expect(result.template).toBe(true)
    expect(mockAxios).toHaveBeenCalledWith(
      expect.objectContaining({
        params: expect.objectContaining({
          templatefilter: 'executable'
        })
      })
    )
  })

  it('includes projectid for project-scoped templates', async () => {
    mockAxios.mockResolvedValue({
      listtemplatesresponse: {
        template: [{ id: 'template-1' }]
      }
    })

    await validateLinksAsync(
      router,
      false,
      {
        templateid: 'template-1',
        projectid: 'project-1'
      },
      true
    )

    expect(mockAxios).toHaveBeenCalledWith(
      expect.objectContaining({
        params: expect.objectContaining({
          projectid: 'project-1',
          templatefilter: 'all'
        })
      })
    )
  })

  it('does not enable links when the template is missing', async () => {
    mockAxios.mockResolvedValue({
      listtemplatesresponse: {
        template: []
      }
    })

    const result = await validateLinksAsync(
      router,
      false,
      { templateid: 'template-1' },
      false
    )

    expect(result.template).toBe(false)
  })

  it('does not call the API for static resources', async () => {
    const result = await validateLinksAsync(
      router,
      true,
      { templateid: 'template-1' },
      true
    )

    expect(result.template).toBe(false)
    expect(mockAxios).not.toHaveBeenCalled()
  })
})
