#version 330 core

layout(location = 0) in vec2 QuadCorner;
layout(location = 1) in vec3 InstanceCenter;
layout(location = 2) in vec2 InstanceSize;
layout(location = 3) in float InstanceRotation;
layout(location = 4) in vec4 InstanceColor;
layout(location = 5) in vec4 InstanceUvRect;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec2 vUv;
out vec4 vColor;
out vec3 vViewPos;

void main() {
    vec2 local = QuadCorner * InstanceSize;
    float c = cos(InstanceRotation);
    float s = sin(InstanceRotation);
    vec2 rotated = vec2(c * local.x - s * local.y, s * local.x + c * local.y);
    vec4 centerView = ModelViewMat * vec4(InstanceCenter, 1.0);
    centerView.xy += rotated;
    vUv = vec2(mix(InstanceUvRect.x, InstanceUvRect.z, QuadCorner.x + 0.5),
               mix(InstanceUvRect.w, InstanceUvRect.y, QuadCorner.y + 0.5));
    vColor = InstanceColor;
    vViewPos = centerView.xyz;
    gl_Position = ProjMat * centerView;
}
