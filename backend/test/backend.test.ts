import * as cdk from 'aws-cdk-lib/core';
import { Template, Match } from 'aws-cdk-lib/assertions';
import { BackendStack } from '../lib/backend-stack';

function buildTemplate() {
  const app = new cdk.App();
  const stack = new BackendStack(app, 'TestStack', {
    env: { account: '123456789012', region: 'ap-southeast-2' },
  });
  return Template.fromStack(stack);
}

describe('BackendStack', () => {
  let template: Template;

  beforeAll(() => {
    template = buildTemplate();
  });

  test('the API can only read the configured budget and shares detection limits', () => {
    template.hasResourceProperties('AWS::Lambda::Function', {
      FunctionName: 'birddex-api',
      Environment: { Variables: {
        DETECT_PER_DAY: { Ref: 'DetectPerDay' },
        DETECT_GLOBAL_PER_DAY: { Ref: 'DetectGlobalPerDay' },
        BUDGET_NAME: { 'Fn::If': ['BudgetEnabled', { Ref: 'MonthlyCostBudget' }, ''] },
      } },
    });
    template.hasResource('AWS::IAM::Policy', {
      Condition: 'BudgetEnabled',
      Properties: {
        PolicyName: 'BirdDexReadMonthlyBudget',
        PolicyDocument: { Statement: [{
          Effect: 'Allow', Action: 'budgets:ViewBudget',
          Resource: { 'Fn::Join': ['', ['arn:', { Ref: 'AWS::Partition' }, ':budgets::123456789012:budget/', {Ref:'MonthlyCostBudget'}]] },
        }] },
      },
    });
  });

  test('monthly budget uses the deployment address and warns on actual and forecast spend', () => {
    template.hasParameter('MonthlyBudgetUsd', { Default: '20' });
    template.hasParameter('BudgetEmail', { NoEcho: true });
    template.hasResourceProperties('AWS::Budgets::Budget', {
      Budget: {
        TimeUnit: 'MONTHLY',
        BudgetLimit: { Amount: { Ref: 'MonthlyBudgetUsd' }, Unit: 'USD' },
      },
      NotificationsWithSubscribers: [50, 75, 90, 100, 100].map((threshold, i) => ({
        Notification: {
          ComparisonOperator: 'GREATER_THAN',
          NotificationType: i === 4 ? 'FORECASTED' : 'ACTUAL',
          Threshold: threshold,
          ThresholdType: 'PERCENTAGE',
        },
        Subscribers: [{ Address: { Ref: 'BudgetEmail' }, SubscriptionType: 'EMAIL' }],
      })),
    });
  });

  test('detection has its own throttle and configurable quotas without reserving capacity', () => {
    template.hasResourceProperties('AWS::ApiGatewayV2::Stage', {
      DefaultRouteSettings: { ThrottlingRateLimit: 100, ThrottlingBurstLimit: 50 },
      RouteSettings: { 'POST /api/detect': { ThrottlingRateLimit: 5, ThrottlingBurstLimit: 5 } },
    });
    template.hasParameter('DetectPerMinute', { Default: '5' });
    template.hasParameter('DetectPerDay', { Default: '30' });
    template.hasParameter('DetectGlobalPerDay', { Default: '1000' });
    template.hasResourceProperties('AWS::Lambda::Function', {
      FunctionName: 'birddex-detect',
      ReservedConcurrentExecutions: Match.absent(),
      Environment: { Variables: {
        DETECT_PER_MINUTE: { Ref: 'DetectPerMinute' },
        DETECT_PER_DAY: { Ref: 'DetectPerDay' },
        DETECT_GLOBAL_PER_DAY: { Ref: 'DetectGlobalPerDay' },
      } },
    });
  });

  // =========================================================
  // S3
  // =========================================================
  test('S3 bucket with versioning and block-all public access', () => {
    template.hasResourceProperties('AWS::S3::Bucket', {
      VersioningConfiguration: { Status: 'Enabled' },
      PublicAccessBlockConfiguration: {
        BlockPublicAcls: true,
        BlockPublicPolicy: true,
        IgnorePublicAcls: true,
        RestrictPublicBuckets: true,
      },
    });
  });

  test('S3 bucket has CORS configuration for PUT and GET', () => {
    template.hasResourceProperties('AWS::S3::Bucket', {
      CorsConfiguration: {
        CorsRules: Match.arrayWith([
          Match.objectLike({
            // CDK serializes methods in declaration order: GET then PUT
            AllowedMethods: Match.arrayWith(['GET', 'PUT']),
          }),
        ]),
      },
    });
  });

  test('S3 bucket has lifecycle rule for noncurrent version expiration', () => {
    template.hasResourceProperties('AWS::S3::Bucket', {
      LifecycleConfiguration: {
        Rules: Match.arrayWith([
          Match.objectLike({
            NoncurrentVersionExpiration: { NoncurrentDays: 30 },
            Status: 'Enabled',
          }),
        ]),
      },
    });
  });

  // =========================================================
  // No VPC/RDS (Neon serverless Postgres)
  // =========================================================
  test('No VPC is created (using Neon)', () => {
    template.resourceCountIs('AWS::EC2::VPC', 0);
  });

  test('No RDS instance is created (using Neon)', () => {
    template.resourceCountIs('AWS::RDS::DBInstance', 0);
  });

  test('No NAT Gateway is created (using Neon)', () => {
    template.resourceCountIs('AWS::EC2::NatGateway', 0);
  });

  // =========================================================
  // Lambda functions
  // =========================================================
  test('Auth Lambda is created with ARM_64 and correct memory', () => {
    template.hasResourceProperties('AWS::Lambda::Function', {
      FunctionName: 'birddex-auth',
      Architectures: ['arm64'],
      MemorySize: 512,
    });
  });

  test('API Lambda is created with ARM_64 and correct memory', () => {
    template.hasResourceProperties('AWS::Lambda::Function', {
      FunctionName: 'birddex-api',
      Architectures: ['arm64'],
      MemorySize: 256,
    });
  });

  test('Detect Lambda is created as container image with 1.5 GiB memory', () => {
    template.hasResourceProperties('AWS::Lambda::Function', {
      FunctionName: 'birddex-detect',
      PackageType: 'Image',
      MemorySize: 1536,
    });
  });

  test('Detect Lambda points at a versioned model in S3', () => {
    template.hasResourceProperties('AWS::Lambda::Function', {
      FunctionName: 'birddex-detect',
      Environment: {
        Variables: Match.objectLike({
          MODEL_S3_KEY: Match.stringLikeRegexp('^models/v\\d+/model\\.onnx$'),
          CLASSES_S3_KEY: Match.stringLikeRegexp('^models/v\\d+/classes\\.txt$'),
        }),
      },
    });
  });

  // =========================================================
  // API Gateway
  // =========================================================
  test('HTTP API is created', () => {
    template.resourceCountIs('AWS::ApiGatewayV2::Api', 1);
  });

  test('HTTP API has CORS preflight config', () => {
    template.hasResourceProperties('AWS::ApiGatewayV2::Api', {
      CorsConfiguration: Match.objectLike({
        AllowCredentials: true,
      }),
    });
  });

  test('Auth route exists', () => {
    template.hasResourceProperties('AWS::ApiGatewayV2::Route', {
      RouteKey: 'ANY /api/auth/{proxy+}',
    });
  });

  test('Detect route exists', () => {
    template.hasResourceProperties('AWS::ApiGatewayV2::Route', {
      RouteKey: 'POST /api/detect',
    });
  });

  test('API catch-all route exists', () => {
    template.hasResourceProperties('AWS::ApiGatewayV2::Route', {
      RouteKey: 'ANY /api/{proxy+}',
    });
  });

  test('API Gateway default stage has throttle settings', () => {
    template.hasResourceProperties('AWS::ApiGatewayV2::Stage', {
      StageName: '$default',
      DefaultRouteSettings: {
        ThrottlingBurstLimit: 50,
        ThrottlingRateLimit: 100,
      },
    });
  });

  // =========================================================
  // Monitoring
  // =========================================================
  test('SNS alarm topic is created', () => {
    template.hasResourceProperties('AWS::SNS::Topic', {
      TopicName: 'birddex-alarms',
    });
  });

  test('Lambda error alarms are created', () => {
    template.resourceCountIs('AWS::CloudWatch::Alarm', 3); // Auth + Api + Detect
  });

  // =========================================================
  // Outputs
  // =========================================================
  test('ApiUrl output is exported', () => {
    template.hasOutput('ApiUrl', {
      Export: { Name: 'BirddexApiUrl' },
    });
  });

  test('BucketName output is exported', () => {
    template.hasOutput('BucketName', {
      Export: { Name: 'BirddexBucketName' },
    });
  });
});
