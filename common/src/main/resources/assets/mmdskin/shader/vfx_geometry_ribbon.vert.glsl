#version 330 core

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 VertexColor;
layout(location = 2) in vec2 VertexUv;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec2 vUv;
out vec4 vColor;
out vec3 vViewPos;

void main() {
    vec4 view = ModelViewMat * vec4(Position, 1.0);
    vUv = VertexUv;
    vColor = VertexColor;
    vViewPos = view.xyz;
    gl_Position = ProjMat * view;
}
