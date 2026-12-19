import type { APIGatewayProxyEventV2, APIGatewayProxyResultV2 } from 'aws-lambda';

const mockQuery = jest.fn();
const mockSend = jest.fn();
jest.mock('../lambda/lib/db.js', () => ({ getDb: async () => mockQuery }), { virtual: true });
jest.mock('onnxruntime-node', () => ({}));
jest.mock('sharp', () => ({}));
jest.mock('@aws-sdk/client-s3', () => ({
  S3Client: class { send = mockSend; },
  GetObjectCommand: class {},
}));

// Load after the mock clients are initialized.
const { handler } = require('../lambda/detect/index.ts') as {
  handler(event: Partial<APIGatewayProxyEventV2>): Promise<APIGatewayProxyResultV2>;
};

test('an exhausted account gets a retry time before S3 access', async () => {
  const previous = process.env;
  process.env = {
    ...previous, DETECT_PER_MINUTE: '5', DETECT_PER_DAY: '30', DETECT_GLOBAL_PER_DAY: '1000',
  };
  try {
    mockQuery.mockResolvedValueOnce([{ userId: 'birdwatcher' }])
      .mockResolvedValueOnce([{ reason: 'user_minute', retry_after: 42 }]);
    const result = await handler({
      headers: { authorization: 'Bearer test-session' },
      body: JSON.stringify({ imageKey: 'images/birdwatcher/photo.jpg' }),
    });
    expect(mockQuery.mock.calls[1].slice(1)).toEqual(['birdwatcher', 5, 30, 1000]);
    expect(result).toMatchObject({
      statusCode: 429,
      headers: { 'Retry-After': '42' },
      body: expect.stringContaining('user_minute'),
    });
    expect(mockSend).not.toHaveBeenCalled();
  } finally {
    process.env = previous;
  }
});
