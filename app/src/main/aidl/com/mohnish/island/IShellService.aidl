package com.mohnish.island;

interface IShellService {
    String exec(String command) = 1;
    String setTorchStrength(String cameraId, int level) = 2;
    String getTorchStrength(String cameraId) = 3;
    String callControl(String action) = 4;
    void destroy() = 16777114;
}
