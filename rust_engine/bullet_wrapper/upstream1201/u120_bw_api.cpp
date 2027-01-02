/**
 * Bullet3 C Wrapper 实现
 *
 * 将 Bullet3 C++ API 封装为纯 C 接口，供 Rust FFI 调用。
 */

#include "u120_bw_api.h"

#include <atomic>

/*
 * Bullet3 classes override operator new (btAlignedAlloc),
 * so std::nothrow placement new is not available.
 * On MSVC (/EHsc), use try-catch to handle allocation failure.
 * On other platforms (-fno-exceptions), OOM will abort.
 */
#if defined(_MSC_VER) || defined(__cpp_exceptions) || defined(__EXCEPTIONS)
  #define U120_BW_TRY try {
  #define U120_BW_CATCH_NULL } catch (...) { return nullptr; }
#else
  #define U120_BW_TRY
  #define U120_BW_CATCH_NULL
#endif

// LinearMath
#include "LinearMath/btDefaultMotionState.h"
#include "LinearMath/btAlignedAllocator.h"

// Collision
#include "BulletCollision/BroadphaseCollision/btDbvtBroadphase.h"
#include "BulletCollision/CollisionDispatch/btDefaultCollisionConfiguration.h"
#include "BulletCollision/CollisionDispatch/btCollisionDispatcher.h"
#include "BulletCollision/CollisionShapes/btSphereShape.h"
#include "BulletCollision/CollisionShapes/btBoxShape.h"
#include "BulletCollision/CollisionShapes/btCapsuleShape.h"

// Dynamics
#include "BulletDynamics/Dynamics/btDiscreteDynamicsWorld.h"
#include "BulletDynamics/Dynamics/btRigidBody.h"
#include "BulletDynamics/ConstraintSolver/btSequentialImpulseConstraintSolver.h"
#include "BulletDynamics/ConstraintSolver/btGeneric6DofSpringConstraint.h"

/* ===== 分配计数器（原子操作，线程安全） ===== */

static std::atomic<int> g_alloc_worlds{0};
static std::atomic<int> g_alloc_shapes{0};
static std::atomic<int> g_alloc_rigid_bodies{0};
static std::atomic<int> g_alloc_constraints{0};
static std::atomic<int> g_alloc_motion_states{0};

U120_BW_AllocStats u120_bw_get_alloc_stats(void) {
    U120_BW_AllocStats s;
    s.worlds        = g_alloc_worlds.load(std::memory_order_relaxed);
    s.shapes        = g_alloc_shapes.load(std::memory_order_relaxed);
    s.rigid_bodies  = g_alloc_rigid_bodies.load(std::memory_order_relaxed);
    s.constraints   = g_alloc_constraints.load(std::memory_order_relaxed);
    s.motion_states = g_alloc_motion_states.load(std::memory_order_relaxed);
    return s;
}

/* ===== 辅助：列主序 float[16] ↔ btTransform ===== */

static btTransform mat4_to_bt(const float* m) {
    // 输入: 列主序 4x4 (OpenGL/glam 格式)
    // m[0..3] = col0, m[4..7] = col1, m[8..11] = col2, m[12..15] = col3
    btMatrix3x3 basis(
        m[0], m[4], m[8],   // row 0
        m[1], m[5], m[9],   // row 1
        m[2], m[6], m[10]   // row 2
    );
    btVector3 origin(m[12], m[13], m[14]);
    return btTransform(basis, origin);
}

static void bt_to_mat4(const btTransform& t, float* m) {
    // 输出: 列主序 4x4
    const btMatrix3x3& b = t.getBasis();
    const btVector3& o = t.getOrigin();
    // col 0
    m[0]  = b[0][0]; m[1]  = b[1][0]; m[2]  = b[2][0]; m[3]  = 0.0f;
    // col 1
    m[4]  = b[0][1]; m[5]  = b[1][1]; m[6]  = b[2][1]; m[7]  = 0.0f;
    // col 2
    m[8]  = b[0][2]; m[9]  = b[1][2]; m[10] = b[2][2]; m[11] = 0.0f;
    // col 3
    m[12] = o[0];    m[13] = o[1];    m[14] = o[2];    m[15] = 1.0f;
}

/* ===== 物理世界 ===== */

// 运动学-动态碰撞过滤回调（宽相阶段拦截，解决头发穿透胸部抖动）
struct U120_KinematicDynamicFilter : public btOverlapFilterCallback {
    bool needBroadphaseCollision(btBroadphaseProxy* proxy0, btBroadphaseProxy* proxy1) const override {
        bool collides = (proxy0->m_collisionFilterGroup & proxy1->m_collisionFilterMask) != 0;
        collides = collides && (proxy1->m_collisionFilterGroup & proxy0->m_collisionFilterMask) != 0;
        if (!collides) return false;

        auto* obj0 = static_cast<btCollisionObject*>(proxy0->m_clientObject);
        auto* obj1 = static_cast<btCollisionObject*>(proxy1->m_clientObject);
        if (!obj0 || !obj1) return true;

        bool k0 = obj0->isKinematicObject();
        bool k1 = obj1->isKinematicObject();
        if (k0 != k1) return false;

        return true;
    }
};

struct U120_BW_World {
    btDefaultCollisionConfiguration* config;
    btCollisionDispatcher* dispatcher;
    btDbvtBroadphase* broadphase;
    btSequentialImpulseConstraintSolver* solver;
    btDiscreteDynamicsWorld* world;
    U120_KinematicDynamicFilter* kinematicFilter;
};

U120_BW_World* u120_bw_world_create(float gravity_x, float gravity_y, float gravity_z) {
    U120_BW_TRY
    U120_BW_World* w = new U120_BW_World();
    w->config     = new btDefaultCollisionConfiguration();
    w->dispatcher = new btCollisionDispatcher(w->config);
    w->broadphase = new btDbvtBroadphase();
    w->solver     = new btSequentialImpulseConstraintSolver();
    w->world      = new btDiscreteDynamicsWorld(
        w->dispatcher, w->broadphase, w->solver, w->config);
    w->world->setGravity(btVector3(gravity_x, gravity_y, gravity_z));
    w->kinematicFilter = nullptr;
    g_alloc_worlds.fetch_add(1, std::memory_order_relaxed);
    return w;
    U120_BW_CATCH_NULL
}

void u120_bw_world_destroy(U120_BW_World* w) {
    if (!w) return;
    delete w->kinematicFilter;
    delete w->world;
    delete w->solver;
    delete w->broadphase;
    delete w->dispatcher;
    delete w->config;
    delete w;
    g_alloc_worlds.fetch_sub(1, std::memory_order_relaxed);
}

void u120_bw_world_step(U120_BW_World* w, float dt, int max_substeps, float fixed_dt) {
    if (!w) return;
    w->world->stepSimulation(dt, max_substeps, fixed_dt);
}

void u120_bw_world_set_gravity(U120_BW_World* w, float x, float y, float z) {
    if (!w) return;
    w->world->setGravity(btVector3(x, y, z));
}

void u120_bw_world_add_rigid_body(U120_BW_World* w, U120_BW_RigidBody* rb, int group, int mask) {
    if (!w || !rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    w->world->addRigidBody(body, (short)group, (short)mask);
}

void u120_bw_world_remove_rigid_body(U120_BW_World* w, U120_BW_RigidBody* rb) {
    if (!w || !rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    w->world->removeRigidBody(body);
}

void u120_bw_world_add_constraint(U120_BW_World* w, U120_BW_Constraint* c, bool disable_collision) {
    if (!w || !c) return;
    btTypedConstraint* constraint = (btTypedConstraint*)c;
    w->world->addConstraint(constraint, disable_collision);
}

void u120_bw_world_remove_constraint(U120_BW_World* w, U120_BW_Constraint* c) {
    if (!w || !c) return;
    btTypedConstraint* constraint = (btTypedConstraint*)c;
    w->world->removeConstraint(constraint);
}

void u120_bw_world_set_kinematic_filter(U120_BW_World* w, bool enabled) {
    if (!w) return;
    if (enabled) {
        if (!w->kinematicFilter) {
            w->kinematicFilter = new U120_KinematicDynamicFilter();
        }
        w->world->getPairCache()->setOverlapFilterCallback(w->kinematicFilter);
    } else {
        w->world->getPairCache()->setOverlapFilterCallback(nullptr);
        delete w->kinematicFilter;
        w->kinematicFilter = nullptr;
    }
}

/* ===== 碰撞形状 ===== */

U120_BW_Shape* u120_bw_shape_sphere(float radius) {
    U120_BW_TRY
    auto* s = new btSphereShape(radius);
    g_alloc_shapes.fetch_add(1, std::memory_order_relaxed);
    return (U120_BW_Shape*)s;
    U120_BW_CATCH_NULL
}

U120_BW_Shape* u120_bw_shape_box(float hx, float hy, float hz) {
    U120_BW_TRY
    auto* s = new btBoxShape(btVector3(hx, hy, hz));
    g_alloc_shapes.fetch_add(1, std::memory_order_relaxed);
    return (U120_BW_Shape*)s;
    U120_BW_CATCH_NULL
}

U120_BW_Shape* u120_bw_shape_capsule(float radius, float height) {
    U120_BW_TRY
    auto* s = new btCapsuleShape(radius, height);
    g_alloc_shapes.fetch_add(1, std::memory_order_relaxed);
    return (U120_BW_Shape*)s;
    U120_BW_CATCH_NULL
}

void u120_bw_shape_destroy(U120_BW_Shape* shape) {
    if (!shape) return;
    delete (btCollisionShape*)shape;
    g_alloc_shapes.fetch_sub(1, std::memory_order_relaxed);
}

/* ===== 刚体 ===== */

U120_BW_RigidBody* u120_bw_rigid_body_create(const U120_BW_RigidBodyInfo* info) {
    if (!info || !info->shape) return nullptr;
    U120_BW_TRY
    btCollisionShape* shape = (btCollisionShape*)info->shape;
    btTransform startTransform = mat4_to_bt(info->initial_transform);

    btVector3 localInertia(0, 0, 0);
    float mass = info->is_kinematic ? 0.0f : info->mass;
    if (mass > 0.0f) {
        shape->calculateLocalInertia(mass, localInertia);
    }

    btDefaultMotionState* motionState = new btDefaultMotionState(startTransform);
    g_alloc_motion_states.fetch_add(1, std::memory_order_relaxed);

    btRigidBody::btRigidBodyConstructionInfo rbInfo(mass, motionState, shape, localInertia);
    rbInfo.m_linearDamping = info->linear_damping;
    rbInfo.m_angularDamping = info->angular_damping;
    rbInfo.m_friction = info->friction;
    rbInfo.m_restitution = info->restitution;
    rbInfo.m_additionalDamping = info->additional_damping;

    btRigidBody* body = new btRigidBody(rbInfo);

    if (info->is_kinematic) {
        body->setCollisionFlags(
            body->getCollisionFlags() | btCollisionObject::CF_KINEMATIC_OBJECT);
        body->setActivationState(DISABLE_DEACTIVATION);
    } else if (info->disable_deactivation) {
        body->setActivationState(DISABLE_DEACTIVATION);
    }

    if (info->no_contact_response) {
        body->setCollisionFlags(
            body->getCollisionFlags() | btCollisionObject::CF_NO_CONTACT_RESPONSE);
    }

    g_alloc_rigid_bodies.fetch_add(1, std::memory_order_relaxed);
    return (U120_BW_RigidBody*)body;
    U120_BW_CATCH_NULL
}

void u120_bw_rigid_body_destroy(U120_BW_RigidBody* rb) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    if (body->getMotionState()) {
        delete body->getMotionState();
        g_alloc_motion_states.fetch_sub(1, std::memory_order_relaxed);
    }
    delete body;
    g_alloc_rigid_bodies.fetch_sub(1, std::memory_order_relaxed);
}

void u120_bw_rigid_body_get_transform(U120_BW_RigidBody* rb, float* matrix4x4) {
    if (!rb || !matrix4x4) return;
    btRigidBody* body = (btRigidBody*)rb;
    btTransform t;
    body->getMotionState()->getWorldTransform(t);
    bt_to_mat4(t, matrix4x4);
}

void u120_bw_rigid_body_set_transform(U120_BW_RigidBody* rb, const float* matrix4x4) {
    if (!rb || !matrix4x4) return;
    btRigidBody* body = (btRigidBody*)rb;
    btTransform t = mat4_to_bt(matrix4x4);
    body->setWorldTransform(t);
    body->getMotionState()->setWorldTransform(t);
}

void u120_bw_rigid_body_get_position(U120_BW_RigidBody* rb, float* x, float* y, float* z) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    btTransform t;
    body->getMotionState()->getWorldTransform(t);
    const btVector3& o = t.getOrigin();
    if (x) *x = o.x();
    if (y) *y = o.y();
    if (z) *z = o.z();
}

void u120_bw_rigid_body_get_rotation(U120_BW_RigidBody* rb, float* x, float* y, float* z, float* w) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    btTransform t;
    body->getMotionState()->getWorldTransform(t);
    btQuaternion q = t.getRotation();
    if (x) *x = q.x();
    if (y) *y = q.y();
    if (z) *z = q.z();
    if (w) *w = q.w();
}

void u120_bw_rigid_body_set_linear_velocity(U120_BW_RigidBody* rb, float x, float y, float z) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->setLinearVelocity(btVector3(x, y, z));
}

void u120_bw_rigid_body_set_angular_velocity(U120_BW_RigidBody* rb, float x, float y, float z) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->setAngularVelocity(btVector3(x, y, z));
}

void u120_bw_rigid_body_get_linear_velocity(U120_BW_RigidBody* rb, float* x, float* y, float* z) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    const btVector3& v = body->getLinearVelocity();
    if (x) *x = v.x();
    if (y) *y = v.y();
    if (z) *z = v.z();
}

void u120_bw_rigid_body_get_angular_velocity(U120_BW_RigidBody* rb, float* x, float* y, float* z) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    const btVector3& v = body->getAngularVelocity();
    if (x) *x = v.x();
    if (y) *y = v.y();
    if (z) *z = v.z();
}

void u120_bw_rigid_body_set_damping(U120_BW_RigidBody* rb, float linear, float angular) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->setDamping(linear, angular);
}

void u120_bw_rigid_body_set_friction(U120_BW_RigidBody* rb, float friction) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->setFriction(friction);
}

void u120_bw_rigid_body_set_restitution(U120_BW_RigidBody* rb, float restitution) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->setRestitution(restitution);
}

void u120_bw_rigid_body_set_activation_state(U120_BW_RigidBody* rb, int state) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->setActivationState(state);
}

void u120_bw_rigid_body_force_activation_state(U120_BW_RigidBody* rb, int state) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->forceActivationState(state);
}

void u120_bw_rigid_body_set_kinematic(U120_BW_RigidBody* rb, bool kinematic) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    int flags = body->getCollisionFlags();
    if (kinematic) {
        flags |= btCollisionObject::CF_KINEMATIC_OBJECT;
    } else {
        flags &= ~btCollisionObject::CF_KINEMATIC_OBJECT;
    }
    body->setCollisionFlags(flags);
    body->setActivationState(DISABLE_DEACTIVATION);
}

float u120_bw_rigid_body_get_mass(U120_BW_RigidBody* rb) {
    if (!rb) return 0.0f;
    btRigidBody* body = (btRigidBody*)rb;
    float inv = body->getInvMass();
    return (inv > 0.0f) ? (1.0f / inv) : 0.0f;
}

void u120_bw_rigid_body_clear_forces(U120_BW_RigidBody* rb) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->clearForces();
}

void u120_bw_rigid_body_reset_motion(U120_BW_RigidBody* rb) {
    if (!rb) return;
    auto* body = (btRigidBody*)rb;
    const btVector3 zero(0, 0, 0);
    body->setLinearVelocity(zero);
    body->setAngularVelocity(zero);
    body->clearForces();
    // saveKinematicState derives velocity from this pose on the next substep.
    body->setInterpolationWorldTransform(body->getWorldTransform());
    body->setInterpolationLinearVelocity(zero);
    body->setInterpolationAngularVelocity(zero);
    body->updateInertiaTensor();
}

void u120_bw_rigid_body_apply_torque(U120_BW_RigidBody* rb, float x, float y, float z) {
    if (!rb) return;
    ((btRigidBody*)rb)->applyTorque(btVector3(x, y, z));
}

void u120_bw_rigid_body_apply_central_force(U120_BW_RigidBody* rb, float x, float y, float z) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->applyCentralForce(btVector3(x, y, z));
}


/* ===== 6DOF 弹簧约束 ===== */

U120_BW_Constraint* u120_bw_6dof_spring_create(
    U120_BW_RigidBody* a, U120_BW_RigidBody* b,
    const float* frame_a_4x4, const float* frame_b_4x4,
    bool use_linear_ref_a)
{
    if (!a || !b || !frame_a_4x4 || !frame_b_4x4) return nullptr;

    btRigidBody* bodyA = (btRigidBody*)a;
    btRigidBody* bodyB = (btRigidBody*)b;
    btTransform frameA = mat4_to_bt(frame_a_4x4);
    btTransform frameB = mat4_to_bt(frame_b_4x4);

    U120_BW_TRY
    btGeneric6DofSpringConstraint* constraint = new btGeneric6DofSpringConstraint(
        *bodyA, *bodyB, frameA, frameB, use_linear_ref_a);
    g_alloc_constraints.fetch_add(1, std::memory_order_relaxed);
    return (U120_BW_Constraint*)constraint;
    U120_BW_CATCH_NULL
}

void u120_bw_constraint_destroy(U120_BW_Constraint* c) {
    if (!c) return;
    delete (btTypedConstraint*)c;
    g_alloc_constraints.fetch_sub(1, std::memory_order_relaxed);
}

void u120_bw_6dof_spring_set_linear_lower_limit(U120_BW_Constraint* c, float x, float y, float z) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setLinearLowerLimit(btVector3(x, y, z));
}

void u120_bw_6dof_spring_set_linear_upper_limit(U120_BW_Constraint* c, float x, float y, float z) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setLinearUpperLimit(btVector3(x, y, z));
}

void u120_bw_6dof_spring_set_angular_lower_limit(U120_BW_Constraint* c, float x, float y, float z) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setAngularLowerLimit(btVector3(x, y, z));
}

void u120_bw_6dof_spring_set_angular_upper_limit(U120_BW_Constraint* c, float x, float y, float z) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setAngularUpperLimit(btVector3(x, y, z));
}

void u120_bw_6dof_spring_enable_spring(U120_BW_Constraint* c, int index, bool on) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->enableSpring(index, on);
}

void u120_bw_6dof_spring_set_stiffness(U120_BW_Constraint* c, int index, float stiffness) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setStiffness(index, stiffness);
}

void u120_bw_6dof_spring_set_damping(U120_BW_Constraint* c, int index, float damping) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setDamping(index, damping);
}

void u120_bw_6dof_spring_set_equilibrium_point(U120_BW_Constraint* c) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setEquilibriumPoint();
}

void u120_bw_6dof_spring_set_param(U120_BW_Constraint* c, int param, float value, int axis) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setParam(param, value, axis);
}

void u120_bw_6dof_spring_use_frame_offset(U120_BW_Constraint* c, bool on) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setUseFrameOffset(on);
}

extern "C" void u120_bw_read_sim_transform(void* body, float* output) {
    if (body && output) bt_to_mat4(static_cast<btRigidBody*>(body)->getWorldTransform(), output);
}
