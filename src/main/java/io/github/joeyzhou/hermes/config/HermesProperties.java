package io.github.joeyzhou.hermes.config;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "hermes")
public class HermesProperties {

    private Security security = new Security();
    private Runtime runtime = new Runtime();
    private Proxy proxy = new Proxy();
    private Guard guard = new Guard();
    private Im im = new Im();
    private Voice voice = new Voice();

    public Security getSecurity() {
        return security;
    }

    public void setSecurity(Security security) {
        this.security = security;
    }

    public Runtime getRuntime() {
        return runtime;
    }

    public void setRuntime(Runtime runtime) {
        this.runtime = runtime;
    }

    public Proxy getProxy() {
        return proxy;
    }

    public void setProxy(Proxy proxy) {
        this.proxy = proxy;
    }

    public Guard getGuard() {
        return guard;
    }

    public void setGuard(Guard guard) {
        this.guard = guard;
    }

    public Im getIm() {
        return im;
    }

    public void setIm(Im im) {
        this.im = im;
    }

    public Voice getVoice() {
        return voice;
    }

    public void setVoice(Voice voice) {
        this.voice = voice;
    }

    public static class Security {
        private String secretKey = "change-me-to-a-32-byte-random-secret";
        private boolean bootstrapDemoData = true;

        public String getSecretKey() {
            return secretKey;
        }

        public void setSecretKey(String secretKey) {
            this.secretKey = secretKey;
        }

        public boolean isBootstrapDemoData() {
            return bootstrapDemoData;
        }

        public void setBootstrapDemoData(boolean bootstrapDemoData) {
            this.bootstrapDemoData = bootstrapDemoData;
        }
    }

    public static class Runtime {
        private String mode = "PROCESS_PROFILE";
        private String profileRootDir = "./data/profiles";
        private String dockerImage = "nousresearch/hermes-agent:v1.1.2";
        private String dockerNetwork = "hermes-net";
        private String controlPlaneProxyUrl = "http://hermes-agent-pro:8080/proxy/v1";
        private int maxProfiles = 20;
        private int portRangeStart = 8700;
        private String hermesCommand = "";
        private int connectTimeoutMs = 5000;
        private int readTimeoutMs = 120000;
        private int sseMaxRetries = 2;
        private long sseRetryBackoffMs = 200L;
        private String defaultFinanceEndpoint = "http://127.0.0.1:8701";
        private String defaultRndEndpoint = "http://127.0.0.1:8702";

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public String getProfileRootDir() {
            return profileRootDir;
        }

        public void setProfileRootDir(String profileRootDir) {
            this.profileRootDir = profileRootDir;
        }

        public String getDockerImage() {
            return dockerImage;
        }

        public void setDockerImage(String dockerImage) {
            this.dockerImage = dockerImage;
        }

        public String getDockerNetwork() {
            return dockerNetwork;
        }

        public void setDockerNetwork(String dockerNetwork) {
            this.dockerNetwork = dockerNetwork;
        }

        public String getControlPlaneProxyUrl() {
            return controlPlaneProxyUrl;
        }

        public void setControlPlaneProxyUrl(String controlPlaneProxyUrl) {
            this.controlPlaneProxyUrl = controlPlaneProxyUrl;
        }

        public int getMaxProfiles() {
            return maxProfiles;
        }

        public void setMaxProfiles(int maxProfiles) {
            this.maxProfiles = maxProfiles;
        }

        public int getPortRangeStart() {
            return portRangeStart;
        }

        public void setPortRangeStart(int portRangeStart) {
            this.portRangeStart = portRangeStart;
        }

        public String getHermesCommand() {
            return hermesCommand;
        }

        public void setHermesCommand(String hermesCommand) {
            this.hermesCommand = hermesCommand;
        }

        public int getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getReadTimeoutMs() {
            return readTimeoutMs;
        }

        public void setReadTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
        }

        public int getSseMaxRetries() {
            return sseMaxRetries;
        }

        public void setSseMaxRetries(int sseMaxRetries) {
            this.sseMaxRetries = sseMaxRetries;
        }

        public long getSseRetryBackoffMs() {
            return sseRetryBackoffMs;
        }

        public void setSseRetryBackoffMs(long sseRetryBackoffMs) {
            this.sseRetryBackoffMs = sseRetryBackoffMs;
        }

        public String getDefaultFinanceEndpoint() {
            return defaultFinanceEndpoint;
        }

        public void setDefaultFinanceEndpoint(String defaultFinanceEndpoint) {
            this.defaultFinanceEndpoint = defaultFinanceEndpoint;
        }

        public String getDefaultRndEndpoint() {
            return defaultRndEndpoint;
        }

        public void setDefaultRndEndpoint(String defaultRndEndpoint) {
            this.defaultRndEndpoint = defaultRndEndpoint;
        }
    }

    public static class Proxy {
        private String openaiBaseUrl = "https://api.openai.com/v1";
        private String openaiApiKey = "";
        private String anthropicBaseUrl = "https://api.anthropic.com/v1";
        private String anthropicApiKey = "";
        private BigDecimal usdToCnyRate = new BigDecimal("7.20");
        private BigDecimal defaultInputPricePer1mUsd = new BigDecimal("0.50");
        private BigDecimal defaultOutputPricePer1mUsd = new BigDecimal("1.50");
        private BigDecimal minReserveUsd = new BigDecimal("0.000100");

        public String getOpenaiBaseUrl() {
            return openaiBaseUrl;
        }

        public void setOpenaiBaseUrl(String openaiBaseUrl) {
            this.openaiBaseUrl = openaiBaseUrl;
        }

        public String getOpenaiApiKey() {
            return openaiApiKey;
        }

        public void setOpenaiApiKey(String openaiApiKey) {
            this.openaiApiKey = openaiApiKey;
        }

        public String getAnthropicBaseUrl() {
            return anthropicBaseUrl;
        }

        public void setAnthropicBaseUrl(String anthropicBaseUrl) {
            this.anthropicBaseUrl = anthropicBaseUrl;
        }

        public String getAnthropicApiKey() {
            return anthropicApiKey;
        }

        public void setAnthropicApiKey(String anthropicApiKey) {
            this.anthropicApiKey = anthropicApiKey;
        }

        public BigDecimal getUsdToCnyRate() {
            return usdToCnyRate;
        }

        public void setUsdToCnyRate(BigDecimal usdToCnyRate) {
            this.usdToCnyRate = usdToCnyRate;
        }

        public BigDecimal getDefaultInputPricePer1mUsd() {
            return defaultInputPricePer1mUsd;
        }

        public void setDefaultInputPricePer1mUsd(BigDecimal defaultInputPricePer1mUsd) {
            this.defaultInputPricePer1mUsd = defaultInputPricePer1mUsd;
        }

        public BigDecimal getDefaultOutputPricePer1mUsd() {
            return defaultOutputPricePer1mUsd;
        }

        public void setDefaultOutputPricePer1mUsd(BigDecimal defaultOutputPricePer1mUsd) {
            this.defaultOutputPricePer1mUsd = defaultOutputPricePer1mUsd;
        }

        public BigDecimal getMinReserveUsd() {
            return minReserveUsd;
        }

        public void setMinReserveUsd(BigDecimal minReserveUsd) {
            this.minReserveUsd = minReserveUsd;
        }
    }

    public static class Guard {
        private boolean onnxEnabled = false;
        private boolean autoDownload = false;
        private boolean piiRedactionEnabled = true;
        private String modelRepo = "zzq980308/shield-onnx-bi";
        private String modelDir = "./models/shield-onnx-bi";
        private String modelFile = "model_int8.onnx";
        private String tokenizerFile = "tokenizer.json";
        private String mode = "REQUIRE_APPROVAL";
        private int maxSeqLength = 1024;
        private int approvalTimeoutMinutes = 5;
        private double blockThreshold = 0.85;
        private double approvalThreshold = 0.60;

        public boolean isOnnxEnabled() {
            return onnxEnabled;
        }

        public void setOnnxEnabled(boolean onnxEnabled) {
            this.onnxEnabled = onnxEnabled;
        }

        public boolean isAutoDownload() {
            return autoDownload;
        }

        public void setAutoDownload(boolean autoDownload) {
            this.autoDownload = autoDownload;
        }

        public boolean isPiiRedactionEnabled() {
            return piiRedactionEnabled;
        }

        public void setPiiRedactionEnabled(boolean piiRedactionEnabled) {
            this.piiRedactionEnabled = piiRedactionEnabled;
        }

        public String getModelRepo() {
            return modelRepo;
        }

        public void setModelRepo(String modelRepo) {
            this.modelRepo = modelRepo;
        }

        public String getModelDir() {
            return modelDir;
        }

        public void setModelDir(String modelDir) {
            this.modelDir = modelDir;
        }

        public String getModelFile() {
            return modelFile;
        }

        public void setModelFile(String modelFile) {
            this.modelFile = modelFile;
        }

        public String getTokenizerFile() {
            return tokenizerFile;
        }

        public void setTokenizerFile(String tokenizerFile) {
            this.tokenizerFile = tokenizerFile;
        }

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public int getMaxSeqLength() {
            return maxSeqLength;
        }

        public void setMaxSeqLength(int maxSeqLength) {
            this.maxSeqLength = maxSeqLength;
        }

        public int getApprovalTimeoutMinutes() {
            return approvalTimeoutMinutes;
        }

        public void setApprovalTimeoutMinutes(int approvalTimeoutMinutes) {
            this.approvalTimeoutMinutes = approvalTimeoutMinutes;
        }

        public double getBlockThreshold() {
            return blockThreshold;
        }

        public void setBlockThreshold(double blockThreshold) {
            this.blockThreshold = blockThreshold;
        }

        public double getApprovalThreshold() {
            return approvalThreshold;
        }

        public void setApprovalThreshold(double approvalThreshold) {
            this.approvalThreshold = approvalThreshold;
        }
    }

    public static class Im {
        private String feishuAppId = "";
        private String feishuAppSecret = "";
        private String feishuVerificationToken = "";
        private String feishuWebhookUrl = "";
        private String wecomCorpId = "";
        private String wecomAgentSecret = "";
        private String wecomCallbackToken = "";
        private String wecomWebhookUrl = "";
        private String controlPlanePublicUrl = "http://127.0.0.1:8080";

        public String getFeishuAppId() {
            return feishuAppId;
        }

        public void setFeishuAppId(String feishuAppId) {
            this.feishuAppId = feishuAppId;
        }

        public String getFeishuAppSecret() {
            return feishuAppSecret;
        }

        public void setFeishuAppSecret(String feishuAppSecret) {
            this.feishuAppSecret = feishuAppSecret;
        }

        public String getFeishuVerificationToken() {
            return feishuVerificationToken;
        }

        public void setFeishuVerificationToken(String feishuVerificationToken) {
            this.feishuVerificationToken = feishuVerificationToken;
        }

        public String getFeishuWebhookUrl() {
            return feishuWebhookUrl;
        }

        public void setFeishuWebhookUrl(String feishuWebhookUrl) {
            this.feishuWebhookUrl = feishuWebhookUrl;
        }

        public String getWecomCorpId() {
            return wecomCorpId;
        }

        public void setWecomCorpId(String wecomCorpId) {
            this.wecomCorpId = wecomCorpId;
        }

        public String getWecomAgentSecret() {
            return wecomAgentSecret;
        }

        public void setWecomAgentSecret(String wecomAgentSecret) {
            this.wecomAgentSecret = wecomAgentSecret;
        }

        public String getWecomCallbackToken() {
            return wecomCallbackToken;
        }

        public void setWecomCallbackToken(String wecomCallbackToken) {
            this.wecomCallbackToken = wecomCallbackToken;
        }

        public String getWecomWebhookUrl() {
            return wecomWebhookUrl;
        }

        public void setWecomWebhookUrl(String wecomWebhookUrl) {
            this.wecomWebhookUrl = wecomWebhookUrl;
        }

        public String getControlPlanePublicUrl() {
            return controlPlanePublicUrl;
        }

        public void setControlPlanePublicUrl(String controlPlanePublicUrl) {
            this.controlPlanePublicUrl = controlPlanePublicUrl;
        }
    }

    public static class Voice {
        private boolean enabled = false;
        private double speakerThreshold = 0.72;
        private String speakerModelRepo = "apache-2.0-clean-room-speaker-ecapa";
        private String speakerModelDir = "./models/speaker-cleanroom";
        private String externalAgentBaseUrl = "";
        private String externalAgentToken = "";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public double getSpeakerThreshold() {
            return speakerThreshold;
        }

        public void setSpeakerThreshold(double speakerThreshold) {
            this.speakerThreshold = speakerThreshold;
        }

        public String getSpeakerModelRepo() {
            return speakerModelRepo;
        }

        public void setSpeakerModelRepo(String speakerModelRepo) {
            this.speakerModelRepo = speakerModelRepo;
        }

        public String getSpeakerModelDir() {
            return speakerModelDir;
        }

        public void setSpeakerModelDir(String speakerModelDir) {
            this.speakerModelDir = speakerModelDir;
        }

        public String getExternalAgentBaseUrl() {
            return externalAgentBaseUrl;
        }

        public void setExternalAgentBaseUrl(String externalAgentBaseUrl) {
            this.externalAgentBaseUrl = externalAgentBaseUrl;
        }

        public String getExternalAgentToken() {
            return externalAgentToken;
        }

        public void setExternalAgentToken(String externalAgentToken) {
            this.externalAgentToken = externalAgentToken;
        }
    }
}
