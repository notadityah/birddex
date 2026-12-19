import * as cdk from "aws-cdk-lib/core";
import { CfnPolicy } from "aws-cdk-lib/aws-iam";
import { CfnBudget } from "aws-cdk-lib/aws-budgets";
import * as s3 from "aws-cdk-lib/aws-s3";
import * as secretsmanager from "aws-cdk-lib/aws-secretsmanager";
import * as lambda from "aws-cdk-lib/aws-lambda";
import {
  NodejsFunction,
  NodejsFunctionProps,
} from "aws-cdk-lib/aws-lambda-nodejs";
import * as apigwv2 from "aws-cdk-lib/aws-apigatewayv2";
import { HttpLambdaIntegration } from "aws-cdk-lib/aws-apigatewayv2-integrations";
import * as cloudfront from "aws-cdk-lib/aws-cloudfront";
import * as origins from "aws-cdk-lib/aws-cloudfront-origins";
import * as acm from "aws-cdk-lib/aws-certificatemanager";
import * as logs from "aws-cdk-lib/aws-logs";
import * as cloudwatch from "aws-cdk-lib/aws-cloudwatch";
import * as sns from "aws-cdk-lib/aws-sns";
import * as cw_actions from "aws-cdk-lib/aws-cloudwatch-actions";
import { Construct } from "constructs";
import * as path from "path";
import { SPA_REWRITE_FUNCTION_CODE } from "./spa-routing";

interface EnvConfig {
  domain?: string;
  allowedOrigins: string[];
  certArn?: string;
  webAclArn?: string;
}

const ENV_CONFIGS: Record<string, EnvConfig> = {
  prod: {
    domain: "birddex.fun",
    allowedOrigins: ["https://birddex.fun"],
  },
  dev: {
    allowedOrigins: ["http://localhost:5173"],
  },
};

export class BackendStack extends cdk.Stack {
  constructor(scope: Construct, id: string, props?: cdk.StackProps) {
    super(scope, id, props);

    const envName = (this.node.tryGetContext("env") as string) ?? "prod";
    const envConfig = ENV_CONFIGS[envName] ?? ENV_CONFIGS.prod;

    const positiveInteger = (name: string, value: number) =>
      new cdk.CfnParameter(this, name, {
        type: "String", default: String(value), allowedPattern: "[1-9][0-9]{0,8}",
      }).valueAsString;
    const email = new cdk.CfnParameter(this, "BudgetEmail", {
      type: "String", default: "", noEcho: true, allowedPattern: "(?:[^@\\s]+@[^@\\s]+)?",
    });
    const monthlyUsd = positiveInteger("MonthlyBudgetUsd", 20);
    // Account-wide spending, including services not tagged by this stack.
    const budget = new CfnBudget(this, "MonthlyCostBudget", {
      budget: {
        budgetType: "COST", timeUnit: "MONTHLY",
        budgetLimit: { amount: cdk.Token.asNumber(monthlyUsd), unit: "USD" },
      },
      notificationsWithSubscribers: [50, 75, 90, 100, "forecast"].map((threshold) => ({
        notification: {
          comparisonOperator: "GREATER_THAN",
          notificationType: threshold === "forecast" ? "FORECASTED" : "ACTUAL",
          thresholdType: "PERCENTAGE",
          threshold: typeof threshold === "number" ? threshold : 100,
        },
        subscribers: [{ subscriptionType: "EMAIL", address: email.valueAsString }],
      })),
    });
    budget.cfnOptions.condition = new cdk.CfnCondition(this, "BudgetEnabled", {
      expression: cdk.Fn.conditionNot(cdk.Fn.conditionEquals(email.valueAsString, "")),
    });

    // Override with context values if provided
    const certArn = this.node.tryGetContext("certArn") as string | undefined;
    const webAclArn = this.node.tryGetContext("webAclArn") as
      | string
      | undefined;
    if (certArn) envConfig.certArn = certArn;
    if (webAclArn) envConfig.webAclArn = webAclArn;

    // =========================================================
    // === S3 ===
    // =========================================================

    // Bird images bucket — versioned so accidental overwrites can be recovered.
    // Old versions auto-expire after 30 days to control storage costs.
    const bucket = new s3.Bucket(this, "BirddexBucket", {
      blockPublicAccess: s3.BlockPublicAccess.BLOCK_ALL,
      encryption: s3.BucketEncryption.S3_MANAGED,
      versioned: true,
      removalPolicy: cdk.RemovalPolicy.RETAIN,
      lifecycleRules: [
        {
          noncurrentVersionExpiration: cdk.Duration.days(30),
        },
      ],
      cors: [
        {
          allowedMethods: [s3.HttpMethods.GET, s3.HttpMethods.PUT],
          allowedOrigins: envConfig.allowedOrigins,
          allowedHeaders: ["Content-Type", "Authorization", "x-amz-*"],
          maxAge: 3000,
        },
      ],
    });

    // Frontend static assets bucket — DESTROY policy since it's just build artifacts
    const frontendBucket = new s3.Bucket(this, "FrontendBucket", {
      blockPublicAccess: s3.BlockPublicAccess.BLOCK_ALL,
      removalPolicy: cdk.RemovalPolicy.DESTROY,
      autoDeleteObjects: true,
    });

    // =========================================================
    // === APP SECRET (Google OAuth + better-auth + Resend + DB) ===
    // =========================================================

    const appSecret = new secretsmanager.Secret(this, "AppSecret", {
      secretName: "/birddex/app/secrets",
      description:
        "BirdDex app secrets: better-auth, Google OAuth, Resend, DATABASE_URL",
      generateSecretString: {
        secretStringTemplate: JSON.stringify({
          BETTER_AUTH_SECRET: "",
          GOOGLE_CLIENT_ID: "",
          GOOGLE_CLIENT_SECRET: "",
          RESEND_API_KEY: "",
          FROM_EMAIL: "noreply@birddex.fun",
          DATABASE_URL: "",
        }),
        generateStringKey: "_placeholder",
      },
    });

    // =========================================================
    // === API GATEWAY ===
    // =========================================================

    const httpApi = new apigwv2.HttpApi(this, "BirddexApi", {
      apiName: "birddex-api",
      corsPreflight: {
        allowCredentials: true,
        allowHeaders: [
          "Content-Type",
          "Authorization",
          "Cookie",
          "X-Requested-With",
        ],
        allowMethods: [
          apigwv2.CorsHttpMethod.GET,
          apigwv2.CorsHttpMethod.POST,
          apigwv2.CorsHttpMethod.PUT,
          apigwv2.CorsHttpMethod.DELETE,
          apigwv2.CorsHttpMethod.OPTIONS,
        ],
        allowOrigins: envConfig.allowedOrigins,
        maxAge: cdk.Duration.hours(1),
      },
    });

    // =========================================================
    // === SHARED LAMBDA CONFIG ===
    // =========================================================

    const LOG_RETENTION = logs.RetentionDays.TWO_WEEKS;

    const sharedBundling: NodejsFunctionProps["bundling"] = {
      // AWS SDK v3 is pre-installed in the Lambda runtime — exclude from bundle to reduce size
      externalModules: ["@aws-sdk/*"],
      minify: true,
      tsconfig: path.join(__dirname, "../lambda/tsconfig.json"),
    };

    const sharedLambdaProps: Partial<NodejsFunctionProps> = {
      runtime: lambda.Runtime.NODEJS_22_X,
      architecture: lambda.Architecture.ARM_64,
      bundling: sharedBundling,
      logRetention: LOG_RETENTION,
    };

    const appBaseUrl = envConfig.domain
      ? `https://${envConfig.domain}`
      : "http://localhost:5173";

    // =========================================================
    // === LAMBDAS ===
    // =========================================================

    // Auth Lambda: 512MB because better-auth + Resend email sending is memory-hungry.
    // 15s timeout allows for cold starts + external calls to Google OAuth / Resend API.
    const authLambda = new NodejsFunction(this, "AuthLambda", {
      ...sharedLambdaProps,
      entry: path.join(__dirname, "../lambda/auth/index.ts"),
      handler: "handler",
      functionName: "birddex-auth",
      memorySize: 512,
      timeout: cdk.Duration.seconds(15),
      environment: {
        APP_SECRET_ARN: appSecret.secretArn,
        APP_BASE_URL: appBaseUrl,
        FRONTEND_ORIGIN: envConfig.allowedOrigins.join(","),
      },
    });

    const daily = positiveInteger("DetectPerDay", 30);
    const globalDaily = positiveInteger("DetectGlobalPerDay", 1000);
    const apiLambda = new NodejsFunction(this, "ApiLambda", {
      ...sharedLambdaProps,
      entry: path.join(__dirname, "../lambda/api/index.ts"),
      handler: "handler",
      functionName: "birddex-api",
      memorySize: 256,
      timeout: cdk.Duration.seconds(10),
      environment: {
        DETECT_PER_DAY: daily,
        DETECT_GLOBAL_PER_DAY: globalDaily,
        BUDGET_ACCOUNT: this.account,
        BUDGET_NAME: cdk.Fn.conditionIf("BudgetEnabled", budget.ref, "").toString(),
        BUCKET_NAME: bucket.bucketName,
        APP_SECRET_ARN: appSecret.secretArn,
        APP_BASE_URL: appBaseUrl,
        FRONTEND_ORIGIN: envConfig.allowedOrigins.join(","),
      },
    });

    const viewBudget = new CfnPolicy(this, "ReadMonthlyBudget", {
      policyName: "BirdDexReadMonthlyBudget",
      roles: [apiLambda.role!.roleName],
      policyDocument: {
        Version: "2012-10-17",
        Statement: [{
          Effect: "Allow",
          Action: "budgets:ViewBudget",
          Resource: `arn:${this.partition}:budgets::${this.account}:budget/${budget.ref}`,
        }],
      },
    });
    viewBudget.cfnOptions.condition = budget.cfnOptions.condition;

    // Detect Lambda: Docker image because onnxruntime-node + ONNX model exceeds 250MB zip limit.
    // x86_64: onnxruntime-node only publishes x86 binaries (no ARM64 support).
    // 1536MB: right-sized down from 3008MB after load testing — enough for ONNX inference.
    // 30s timeout: model download from S3 on cold start can take 10-15s.
    // Model versioning: bump MODEL_VERSION after uploading the new model + classes.txt
    // to s3://<bucket>/models/<version>/. The env var change recycles warm containers,
    // so all instances pick up the new model atomically on deploy.
    const MODEL_VERSION = "v2";
    const detectLambda = new lambda.DockerImageFunction(this, "DetectLambda", {
      code: lambda.DockerImageCode.fromImageAsset(path.join(__dirname, ".."), {
        file: "lambda/detect/Dockerfile",
        exclude: ["node_modules", "cdk.out", "test", "lib", "bin", "*.js", "*.d.ts"],
      }),
      functionName: "birddex-detect",
      architecture: lambda.Architecture.X86_64,
      memorySize: 1536,
      // Small regional accounts cannot leave the required 100 slots unreserved.
      reservedConcurrentExecutions:
        this.node.tryGetContext("reserveDetection") === "true" ? 5 : undefined,
      timeout: cdk.Duration.seconds(30),
      ephemeralStorageSize: cdk.Size.mebibytes(1024),
      logRetention: LOG_RETENTION,
      environment: {
        APP_SECRET_ARN: appSecret.secretArn,
        BUCKET_NAME: bucket.bucketName,
        MODEL_S3_KEY: `models/${MODEL_VERSION}/model.onnx`,
        DETECT_PER_MINUTE: positiveInteger("DetectPerMinute", 5),
        DETECT_PER_DAY: daily,
        DETECT_GLOBAL_PER_DAY: globalDaily,
        CLASSES_S3_KEY: `models/${MODEL_VERSION}/classes.txt`,
      },
    });

    // =========================================================
    // === IAM GRANTS ===
    // =========================================================

    appSecret.grantRead(authLambda);
    appSecret.grantRead(apiLambda);
    appSecret.grantRead(detectLambda);

    bucket.grantPut(apiLambda, "images/*");
    bucket.grantRead(apiLambda, "images/*");
    bucket.grantDelete(apiLambda, "images/*");

    bucket.grantRead(detectLambda, "models/*");
    bucket.grantRead(detectLambda, "images/*");

    // Rate limit the default stage: 100 rps steady-state, 50 burst.
    // Prevents abuse without impacting legitimate users. API GW returns 429 on breach.
    const defaultStage = httpApi.defaultStage?.node.defaultChild as apigwv2.CfnStage;
    defaultStage.addPropertyOverride("DefaultRouteSettings", {
      ThrottlingBurstLimit: 50,
      ThrottlingRateLimit: 100,
    });

    // =========================================================
    // === API GATEWAY ROUTES ===
    // =========================================================

    httpApi.addRoutes({
      path: "/api/auth/{proxy+}",
      methods: [apigwv2.HttpMethod.ANY],
      integration: new HttpLambdaIntegration("AuthIntegration", authLambda),
    });

    const [detectRoute] = httpApi.addRoutes({
      path: "/api/detect",
      methods: [apigwv2.HttpMethod.POST],
      integration: new HttpLambdaIntegration("DetectIntegration", detectLambda),
    });
    defaultStage.addPropertyOverride("RouteSettings", {
      "POST /api/detect": { ThrottlingRateLimit: 5, ThrottlingBurstLimit: 5 },
    });
    defaultStage.node.addDependency(detectRoute);

    httpApi.addRoutes({
      path: "/api/{proxy+}",
      methods: [apigwv2.HttpMethod.ANY],
      integration: new HttpLambdaIntegration("ApiIntegration", apiLambda),
    });

    // =========================================================
    // === CLOUDFRONT ===
    // =========================================================

    const oac = new cloudfront.S3OriginAccessControl(this, "FrontendOAC", {
      signing: cloudfront.Signing.SIGV4_NO_OVERRIDE,
    });

    // SPA routing: rewrite client-side routes (/mydex, /gallery, ...) to /index.html on
    // the S3 default behavior only. Don't use distribution-level errorResponses for
    // this: CloudFront applies them to every behavior, so they turned /api/* 403/404s
    // into `200 index.html`. See lib/spa-routing.ts.
    const spaRewriteFunction = new cloudfront.Function(
      this,
      "SpaRewriteFunction",
      {
        code: cloudfront.FunctionCode.fromInline(SPA_REWRITE_FUNCTION_CODE),
        runtime: cloudfront.FunctionRuntime.JS_2_0,
        comment: "Rewrite SPA routes to /index.html (S3 default behavior only)",
      },
    );

    const distributionProps: cloudfront.DistributionProps = {
      // Belt and braces with the LIST permission below: "/" always maps to an object,
      // never a bucket listing (the SPA function also rewrites "/" to /index.html).
      defaultRootObject: "index.html",
      defaultBehavior: {
        origin: origins.S3BucketOrigin.withOriginAccessControl(frontendBucket, {
          originAccessControl: oac,
          // LIST lets S3 answer 404 (not 403) for a missing asset. Viewers can't
          // trigger a bucket listing: the function sends every extensionless path
          // (including "/") to /index.html, and no query strings reach the origin.
          originAccessLevels: [
            cloudfront.AccessLevel.READ,
            cloudfront.AccessLevel.LIST,
          ],
        }),
        viewerProtocolPolicy: cloudfront.ViewerProtocolPolicy.REDIRECT_TO_HTTPS,
        cachePolicy: cloudfront.CachePolicy.CACHING_OPTIMIZED,
        functionAssociations: [
          {
            function: spaRewriteFunction,
            eventType: cloudfront.FunctionEventType.VIEWER_REQUEST,
          },
        ],
      },
      additionalBehaviors: {
        "/api/*": {
          origin: new origins.HttpOrigin(
            `${httpApi.apiId}.execute-api.${this.region}.amazonaws.com`,
          ),
          viewerProtocolPolicy:
            cloudfront.ViewerProtocolPolicy.REDIRECT_TO_HTTPS,
          cachePolicy: cloudfront.CachePolicy.CACHING_DISABLED,
          originRequestPolicy:
            cloudfront.OriginRequestPolicy.ALL_VIEWER_EXCEPT_HOST_HEADER,
          allowedMethods: cloudfront.AllowedMethods.ALLOW_ALL,
        },
      },
      // No errorResponses: they are distribution-wide and would mask API errors.
    };

    // Custom domain + cert are optional — dev deployments use the default CloudFront domain.
    // Cert must be in us-east-1 (CloudFront requirement). WAF is also optional.
    if (envConfig.certArn && envConfig.domain) {
      Object.assign(distributionProps, {
        domainNames: [envConfig.domain, `www.${envConfig.domain}`],
        certificate: acm.Certificate.fromCertificateArn(
          this,
          "Cert",
          envConfig.certArn,
        ),
      });
    }

    if (envConfig.webAclArn) {
      Object.assign(distributionProps, {
        webAclId: envConfig.webAclArn,
      });
    }

    const distribution = new cloudfront.Distribution(
      this,
      "Distribution",
      distributionProps,
    );

    // CDK warns on every S3 origin with LIST access. The risk (GET / listing the bucket)
    // is covered: defaultRootObject is set and the SPA function rewrites "/".
    cdk.Annotations.of(distribution).acknowledgeWarning(
      "@aws-cdk/aws-cloudfront-origins:listBucketSecurityRisk",
      "defaultRootObject is index.html and the SPA rewrite function maps / to /index.html",
    );

    // =========================================================
    // === MONITORING ===
    // =========================================================

    const alarmTopic = new sns.Topic(this, "AlarmTopic", {
      topicName: "birddex-alarms",
    });

    const alarmAction = new cw_actions.SnsAction(alarmTopic);

    // Lambda error alarms
    for (const [name, fn] of Object.entries({
      Auth: authLambda,
      Api: apiLambda,
      Detect: detectLambda,
    })) {
      const alarm = fn
        .metricErrors({ period: cdk.Duration.minutes(5) })
        .createAlarm(this, `${name}ErrorAlarm`, {
          alarmName: `birddex-${name.toLowerCase()}-errors`,
          threshold: 1,
          evaluationPeriods: 1,
          treatMissingData: cloudwatch.TreatMissingData.NOT_BREACHING,
        });
      alarm.addAlarmAction(alarmAction);
    }

    // =========================================================
    // === OUTPUTS ===
    // =========================================================

    new cdk.CfnOutput(this, "ApiUrl", {
      description: "HTTP API Gateway endpoint URL",
      value: httpApi.apiEndpoint,
      exportName: "BirddexApiUrl",
    });

    new cdk.CfnOutput(this, "BucketName", {
      description: "S3 bucket name",
      value: bucket.bucketName,
      exportName: "BirddexBucketName",
    });

    new cdk.CfnOutput(this, "CloudFrontUrl", {
      description: "CloudFront distribution URL",
      value: `https://${distribution.distributionDomainName}`,
      exportName: "BirddexCloudFrontUrl",
    });

    new cdk.CfnOutput(this, "FrontendBucketName", {
      description: "Frontend S3 bucket name",
      value: frontendBucket.bucketName,
      exportName: "BirddexFrontendBucketName",
    });

    new cdk.CfnOutput(this, "AlarmTopicArn", {
      description: "SNS topic for alarms — subscribe your email",
      value: alarmTopic.topicArn,
      exportName: "BirddexAlarmTopicArn",
    });
  }
}
