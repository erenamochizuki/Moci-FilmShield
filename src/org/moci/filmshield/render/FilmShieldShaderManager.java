package org.moci.filmshield.render;

import java.util.HashMap;
import java.util.Map;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GLContext;

import com.fs.starfarer.api.Global;
import org.apache.log4j.Logger;

/**
 * 着色器管理器 - 负责加载、编译和管理所有着色器
 * 参考光环src的实现模式
 */
public class FilmShieldShaderManager {
    
    private Map<String, Integer> shaders = new HashMap<>();
    private boolean openGL20Supported = false;
    private static final Logger LOG = Global.getLogger(FilmShieldShaderManager.class);
    private static FilmShieldShaderManager shared;
    private final java.util.Set<String> reportedSources = new java.util.HashSet<>();
    private final java.util.Set<Integer> reportedReuse = new java.util.HashSet<>();
    // 编译或链接失败的程序：源码有错，重试结果不会变。记住后直接返回 0，不再每秒重读文件、重编译、刷日志。
    private final java.util.Set<String> failedPrograms = new java.util.HashSet<>();
    // 暂时性异常（如当时还没有 GL 上下文）保留重试，同一种异常只记一次日志
    private final java.util.Set<String> reportedExceptions = new java.util.HashSet<>();

    /**
     * 进程内共享实例（与抽离前 Moci 的单例一致）。只在渲染线程调用。
     * 战斗结束时引擎不会调用图层插件的 cleanup，共享后着色器程序只编译一次，不会每场泄漏。
     */
    public static FilmShieldShaderManager getShared() {
        if (shared == null) shared = new FilmShieldShaderManager();
        return shared;
    }
    
    public FilmShieldShaderManager() {
        checkOpenGLSupport();
    }
    
    private void checkOpenGLSupport() {
        try {
            openGL20Supported = GLContext.getCapabilities().OpenGL20;
        } catch (Exception e) {
            openGL20Supported = false;
            LOG.warn("[FILMSHIELD_SHADER] OpenGL capability check failed", e);
        }
    }
    
    /**
     * 创建并编译着色器程序
     * @param vertPath 顶点着色器路径
     * @param fragPath 片段着色器路径
     * @param shaderKey 着色器唯一标识
     * @return 着色器程序ID，失败返回0
     */
    public int createShader(String vertPath, String fragPath, String shaderKey) {
        return createShader(vertPath, fragPath, shaderKey, 0);
    }

    int createShader(String vertPath, String fragPath, String shaderKey, int instanceAttributes) {
        checkOpenGLSupport();
        if (!openGL20Supported) {
            LOG.warn("[FILMSHIELD_SHADER] Skip createShader (OpenGL 2.0 not supported)");
            return 0;
        }
        
        if (failedPrograms.contains(shaderKey)) {
            return 0;
        }

        if (shaders.containsKey(shaderKey)) {
            if (isShaderValid(shaderKey)) {
                if (reportedReuse.add(shaders.get(shaderKey)))
                    LOG.info("[FILMSHIELD_SHADER] reuse key=" + shaderKey + ", program=" + shaders.get(shaderKey));
                return shaders.get(shaderKey);
            }
            // 缓存的程序句柄已失效时丢弃并重新编译，避免共享缓存把渲染器永久锁在降级模式
            shaders.remove(shaderKey);
            LOG.warn("[FILMSHIELD_SHADER] cached program invalid key=" + shaderKey + "; recompiling");
        }
        
        try {
            // 读取着色器源码
            String vertSource = Global.getSettings().loadText(vertPath);
            String fragSource = Global.getSettings().loadText(fragPath);
            if (instanceAttributes > 0) {
                vertSource = instanced(vertSource);
                fragSource = instanced(fragSource);
            }
            String vertHash = sourceHash(vertSource), fragHash = sourceHash(fragSource);
            if (reportedSources.add(shaderKey + vertHash + fragHash))
                LOG.info("[FILMSHIELD_SHADER] source key=" + shaderKey + ", vert=" + vertPath
                        + ", frag=" + fragPath + ", vertSha256=" + vertHash + ", fragSha256=" + fragHash);
            
            // 创建着色器程序
            int programID = createShaderProgram(vertSource, fragSource, instanceAttributes);
            
            if (programID != 0) {
                shaders.put(shaderKey, programID);
                LOG.info("[FILMSHIELD_SHADER] linked key=" + shaderKey + ", program=" + programID);
                return programID;
            } else {
                failedPrograms.add(shaderKey);
                LOG.warn("[FILMSHIELD_SHADER] Program build failed key=" + shaderKey
                        + "; compile/link errors are logged above, not retrying until restart");
                return 0;
            }
            
        } catch (Exception e) {
            // 暂时性失败（例如还没有 GL 上下文）：返回 0 让渲染器按间隔重试并退回固定管线
            if (reportedExceptions.add(shaderKey + ":" + e.getClass().getName() + ":" + e.getMessage()))
                LOG.error("[FILMSHIELD_SHADER] Exception while creating program key=" + shaderKey + " (logged once)", e);
            return 0;
        }
    }

    /**
     * 获取已创建的着色器
     * @param shaderKey 着色器标识
     * @return 着色器程序ID，不存在返回0
     */
    public int getShader(String shaderKey) {
        Integer shader = shaders.get(shaderKey);
        return shader != null ? shader : 0;
    }
    private static String sourceHash(String source) throws java.security.NoSuchAlgorithmException {
        byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                .digest(source.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder result = new StringBuilder();
        for (byte b : hash) result.append(String.format("%02x", b & 255));
        return result.toString();
    }
    
    /**
     * 检查着色器是否存在且有效
     */
    public boolean isShaderValid(String shaderKey) {
        Integer shaderID = shaders.get(shaderKey);
        if (shaderID == null || shaderID == 0) {
            return false;
        }
        
        return GL20.glIsProgram(shaderID);
    }
    
    /**
     * 创建单个着色器对象
     */
    private int createShader(String source, int shaderType) {
        int shaderID = GL20.glCreateShader(shaderType);
        GL20.glShaderSource(shaderID, source);
        GL20.glCompileShader(shaderID);
        
        // 检查编译状态
        if (GL20.glGetShaderi(shaderID, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(shaderID, GL20.glGetShaderi(shaderID, GL20.GL_INFO_LOG_LENGTH));
            LOG.error("[FILMSHIELD_SHADER] Compile failed type=" + shaderType + " log=\n" + log);
            GL20.glDeleteShader(shaderID);
            return 0;
        }
        
        return shaderID;
    }
    
    /**
     * 创建着色器程序
     */
    private static String instanced(String source) {
        int line = source.indexOf('\n') + 1;
        return source.substring(0, line) + "#define FILMSHIELD_BATCH 1\n" + source.substring(line);
    }

    private int createShaderProgram(String vertSource, String fragSource, int instanceAttributes) {
        int programID = GL20.glCreateProgram();
        int vertShader = createShader(vertSource, GL20.GL_VERTEX_SHADER);
        int fragShader = createShader(fragSource, GL20.GL_FRAGMENT_SHADER);
        
        if (vertShader == 0 || fragShader == 0) {
            Global.getLogger(this.getClass()).error("Failed to compile shaders - vertex: " + vertShader + ", fragment: " + fragShader);
            if (vertShader != 0) GL20.glDeleteShader(vertShader);
            if (fragShader != 0) GL20.glDeleteShader(fragShader);
            GL20.glDeleteProgram(programID);
            return 0;
        }
        
        // 链接程序
        GL20.glAttachShader(programID, vertShader);
        GL20.glAttachShader(programID, fragShader);
        if (instanceAttributes > 0) {
            GL20.glBindAttribLocation(programID, 0, "corner");
            for (int i = 0; i < instanceAttributes; i++) GL20.glBindAttribLocation(programID, i + 1, "a" + i);
        }
        GL20.glLinkProgram(programID);
        
        // 检查链接状态
        if (GL20.glGetProgrami(programID, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String error = GL20.glGetProgramInfoLog(programID, GL20.glGetProgrami(programID, GL20.GL_INFO_LOG_LENGTH));
            Global.getLogger(this.getClass()).error("Shader program linking failed:\n" + error);
            LOG.error("[FILMSHIELD_SHADER] Link failed log=\n" + error);
            
            GL20.glDeleteProgram(programID);
            GL20.glDeleteShader(vertShader);
            GL20.glDeleteShader(fragShader);
            return 0;
        }
        
        // 清理着色器对象（程序已链接，不再需要）
        GL20.glDeleteShader(vertShader);
        GL20.glDeleteShader(fragShader);
        
        return programID;
    }
    
    /**
     * 清理所有着色器
     */
    public void cleanup() {
        for (Map.Entry<String, Integer> entry : shaders.entrySet()) {
            GL20.glDeleteProgram(entry.getValue());
        }
        shaders.clear();
        failedPrograms.clear();
    }
    
    public boolean isOpenGL20Supported() {
        return openGL20Supported;
    }
    
    /**
     * 获取着色器统计信息
     */
    public void printShaderStats() {
        // Stats available but not logged to reduce console spam
    }
}
