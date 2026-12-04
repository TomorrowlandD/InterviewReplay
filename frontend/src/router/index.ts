import { createRouter, createWebHashHistory, createWebHistory } from 'vue-router'
import InterviewListView from '@/views/InterviewListView.vue'
import InterviewDetailView from '@/views/InterviewDetailView.vue'

const useHashHistory = import.meta.env.VITE_USE_MOCK === 'true'

const router = createRouter({
  history: useHashHistory ? createWebHashHistory() : createWebHistory(),
  routes: [
    {
      path: '/',
      name: 'interview-list',
      component: InterviewListView,
    },
    {
      path: '/interviews/:id',
      name: 'interview-detail',
      component: InterviewDetailView,
      props: (route) => ({ id: Number(route.params.id) }),
    },
  ],
})

export default router
