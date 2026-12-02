import { createRouter, createWebHistory } from 'vue-router'
import InterviewListView from '@/views/InterviewListView.vue'
import InterviewDetailView from '@/views/InterviewDetailView.vue'

const router = createRouter({
  history: createWebHistory(),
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
